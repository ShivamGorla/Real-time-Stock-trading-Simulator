/* StockSim live market workspace and virtual trading engine.
 * Preserves server-only pricing, UUID idempotency, pending-order reconciliation,
 * serialized post-trade account refresh, and BFCache-safe polling.
 */
(function () {
    'use strict';
    document.addEventListener('DOMContentLoaded', function () {
        const workspace = document.getElementById('market-workspace');
        if (!workspace) return;

        const $ = (id) => document.getElementById(id);
        const fmt = StockSim.formatINR;
        const num = (value) => Number(value) || 0;
        const initialUrlSymbol = (new URLSearchParams(window.location.search).get('symbol') || '').trim().toUpperCase() || null;

        const state = {
            stocks: [], symbol: null, side: 'BUY', range: '1D',
            history: [], portfolio: null, orders: [], pending: null,
            submitting: false, activeHistoryRequest: 0, alive: true, identityReady: false,
            urlSymbolApplied: false
        };
        const ids = {
            search: $('market-search'), list: $('market-stock-list'), marketCount: $('market-count'),
            banner: $('market-banner'), status: $('trading-status'),
            symbol: $('market-selected-symbol'), company: $('market-selected-company'),
            price: $('market-selected-price'), change: $('market-selected-change'),
            asOf: $('market-last-updated'), range: $('market-range-label'),
            chart: $('market-chart'), chartPath: $('market-chart-line'),
            chartArea: $('market-chart-area'), chartDot: $('market-chart-dot'),
            chartEmpty: $('market-chart-empty'), chartMin: $('market-chart-low'),
            chartMax: $('market-chart-high'), windowDelta: $('market-window-delta'),
            orderForm: $('trade-order-form'), orderSymbol: $('trade-order-symbol'),
            orderSide: $('trade-order-side'), orderQty: $('trade-order-quantity'),
            orderEstimated: $('trade-order-estimated'), orderBalance: $('trade-order-balance'),
            orderHeld: $('trade-order-held'), orderSubmit: $('trade-order-submit'),
            orderFeedback: $('trade-order-feedback'), orderRetry: $('trade-order-reconcile'),
            ordersBody: $('live-orders-body'), ordersEmpty: $('live-orders-empty'),
            ordersWrap: $('market-orders-table-wrap'),
            portfolioError: $('portfolio-loading-error'),
            refresh: $('trading-refresh'),
            cash: $('user-balance')
        };
        const POLL_MS = 15000;
        let refreshInProgress = false;
        let accountsRequest = null;
        let historyController = null;
        let pendingStorageKey = null;
        let listSignature = '', ordersSignature = '';
        let searchTimer;

        function savePending(pending) {
            state.pending = pending;
            if (ids.orderRetry) ids.orderRetry.hidden = !pending;
            try {
                if (pending) sessionStorage.setItem(pendingStorageKey, JSON.stringify(pending));
                else sessionStorage.removeItem(pendingStorageKey);
            } catch (_) { /* In-page idempotency remains active if sessionStorage is blocked. */ }
        }

        function el(tag, className, text) {
            const node = document.createElement(tag);
            if (className) node.className = className;
            if (text !== undefined) node.textContent = String(text);
            return node;
        }
        function feedback(message, good) {
            if (!ids.orderFeedback) return;
            ids.orderFeedback.textContent = message;
            ids.orderFeedback.className = 'market-feedback ' + (good ? 'is-good' : 'is-bad');
            ids.orderFeedback.hidden = false;
        }
        function marketNotice(message, error) {
            if (!ids.banner) return;
            ids.banner.textContent = message;
            ids.banner.className = 'market-banner' + (error ? ' is-bad' : '');
            ids.banner.hidden = false;
        }
        function clearMarketNotice() { if (ids.banner) ids.banner.hidden = true; }

        function selectedStock() { return state.stocks.find(s => s.symbol === state.symbol) || null; }
        function selectedHolding() {
            return (state.portfolio?.holdings || []).find(h => h.symbol === state.symbol && num(h.quantity) > 0);
        }
        function safeDate(value) {
            if (!value) return 'Not available';
            const dt = new Date(value);
            return Number.isNaN(dt.getTime()) ? 'Not available' : dt.toLocaleString('en-IN', { dateStyle: 'medium', timeStyle: 'short' });
        }
        function priceChange(stock) {
            const delta = num(stock.change);
            const percent = num(stock.changePercent);
            const sign = delta >= 0 ? '+' : '−';
            return `${sign}${fmt(Math.abs(delta))} (${sign}${Math.abs(percent).toFixed(2)}%)`;
        }
        function setText(node, value) { if (node && (node.textContent !== value || node.firstElementChild)) node.textContent = value; }

        function renderMarketList() {
            if (!ids.list) return;
            const query = (ids.search?.value || '').trim().toLowerCase();
            const signature = JSON.stringify([query, state.symbol, state.stocks]);
            if (signature === listSignature) return;
            listSignature = signature;
            const focusedSymbol = ids.list.contains(document.activeElement) ? document.activeElement.dataset.symbol : null;
            const list = state.stocks.filter(s =>
                String(s.symbol || '').toLowerCase().includes(query) ||
                String(s.companyName || '').toLowerCase().includes(query)
            );
            ids.list.replaceChildren();
            setText(ids.marketCount, `${list.length} / ${state.stocks.length} stocks`);
            if (!list.length) {
                ids.list.appendChild(el('p', 'market-muted market-empty', state.stocks.length ?
                    'No matching stocks.' : 'No stocks returned by the server.'));
                return;
            }
            list.forEach(stock => {
                const btn = el('button', 'market-stock-row' + (state.symbol === stock.symbol ? ' is-selected' : ''));
                btn.type = 'button';
                btn.dataset.symbol = stock.symbol;
                btn.setAttribute('aria-pressed', String(state.symbol === stock.symbol));
                const top = el('span', 'market-stock-top');
                top.append(el('strong', '', stock.symbol), el('span', 'num', fmt(stock.currentPrice)));
                const bottom = el('span', 'market-stock-bottom');
                bottom.append(el('span', 'market-clamp', stock.companyName || stock.symbol));
                const change = el('span', 'num ' + (num(stock.change) >= 0 ? 'is-gain' : 'is-loss'),
                    `${num(stock.changePercent) >= 0 ? '+' : ''}${num(stock.changePercent).toFixed(2)}%`);
                bottom.appendChild(change);
                btn.append(top, bottom);
                btn.addEventListener('click', () => selectStock(stock.symbol));
                ids.list.appendChild(btn);
            });
            if (focusedSymbol) Array.from(ids.list.children).find(node => node.dataset.symbol === focusedSymbol)?.focus({ preventScroll: true });
        }

        function renderSelection() {
            const stock = selectedStock();
            if (!stock) {
                setText(ids.symbol, 'Select a stock');
                setText(ids.company, 'No stock selected');
                setText(ids.price, '—');
                setText(ids.change, '—');
                if (ids.change) ids.change.className = 'market-change';
                setText(ids.asOf, '—');
                if (ids.orderSymbol) ids.orderSymbol.value = '';
                updateEstimate();
                return;
            }
            setText(ids.symbol, stock.symbol);
            setText(ids.company, stock.companyName || stock.symbol);
            setText(ids.price, fmt(stock.currentPrice));
            if (ids.change) {
                ids.change.className = 'market-change num ' + (num(stock.change) >= 0 ? 'is-gain' : 'is-loss');
                ids.change.replaceChildren(
                    document.createTextNode(priceChange(stock) + ' '),
                    el('span', 'market-change-ref', '· Last tick')
                );
            }
            setText(ids.asOf, 'Simulated tick: ' + safeDate(stock.lastUpdated));
            if (ids.orderSymbol) ids.orderSymbol.value = stock.symbol;
            updateEstimate();
        }

        function selectStock(symbol) {
            if (!state.stocks.some(s => s.symbol === symbol)) return;
            if (state.symbol === symbol) return;
            state.symbol = symbol;
            state.history = [];
            renderMarketList();
            renderSelection();
            renderChart();
            loadHistory();
        }

        function rangeData() {
            const valid = state.history.filter(h => Number.isFinite(Number(h.price)) &&
                Number(h.price) > 0 && Number.isFinite(new Date(h.recordedAt).getTime()));
            if (state.range === 'ALL') return valid;
            const now = Date.now();
            const span = state.range === '1D' ? 86400000 : state.range === '1W' ? 604800000 : 2592000000;
            return valid.filter(h => new Date(h.recordedAt).getTime() >= now - span);
        }

        function renderChart() {
            if (!ids.chart) return;
            const series = rangeData();
            setText(ids.range, `${state.range} · ${series.length} simulated updates`);
            ids.chartEmpty.hidden = series.length !== 0;
            ids.chart.hidden = series.length === 0;
            if (!series.length) {
                ids.chartPath.setAttribute('d', '');
                ids.chartArea.setAttribute('d', '');
                ids.chartDot.setAttribute('r', '0');
                setText(ids.chartMin, ''); setText(ids.chartMax, '');
                if (ids.windowDelta) { ids.windowDelta.textContent = ''; ids.windowDelta.className = 'market-window-delta'; }
                return;
            }
            const prices = series.map(x => Number(x.price));
            const minimum = Math.min(...prices), maximum = Math.max(...prices);
            const firstPrice = prices[0], lastPrice = prices[prices.length - 1];
            const windowDiff = lastPrice - firstPrice;
            const windowPct = firstPrice > 0 ? (windowDiff / firstPrice) * 100 : 0;
            const pad = Math.max((maximum - minimum) * .12, Math.max(maximum, 1) * .003);
            const lo = minimum - pad, hi = maximum + pad;
            const W = 720, H = 260, top = 18, bottom = 240;
            const x = i => 16 + (series.length < 2 ? .5 : i / (series.length - 1)) * (W - 32);
            const y = value => top + (hi - value) / (hi - lo) * (bottom - top);
            const pairs = prices.map((p, i) => [x(i), y(p)]);
            const path = pairs.map(([px, py], i) => `${i ? 'L' : 'M'}${px.toFixed(2)} ${py.toFixed(2)}`).join(' ');
            const last = pairs[pairs.length - 1];
            ids.chartPath.setAttribute('d', path);
            ids.chartArea.setAttribute('d', `${path} L${last[0].toFixed(2)} ${bottom} L${pairs[0][0].toFixed(2)} ${bottom} Z`);
            ids.chartDot.setAttribute('cx', last[0]); ids.chartDot.setAttribute('cy', last[1]);
            ids.chartDot.setAttribute('r', '4.5');
            const positive = lastPrice >= firstPrice;
            const color = getComputedStyle(document.documentElement).getPropertyValue(positive ? '--gain' : '--loss').trim();
            ids.chartPath.setAttribute('stroke', color);
            ids.chartArea.setAttribute('fill', color);
            ids.chartDot.setAttribute('fill', color);
            setText(ids.chartMin, `Low ${fmt(minimum)}`);
            setText(ids.chartMax, `High ${fmt(maximum)}`);
            if (ids.windowDelta) {
                const sign = windowDiff >= 0 ? '+' : '−';
                ids.windowDelta.textContent = `${state.range} change: ${sign}${fmt(Math.abs(windowDiff))} (${sign}${Math.abs(windowPct).toFixed(2)}%)`;
                ids.windowDelta.className = 'market-window-delta ' + (positive ? 'is-gain' : 'is-loss');
            }
        }

        async function loadHistory() {
            const requestNo = ++state.activeHistoryRequest;
            const symbol = state.symbol;
            if (historyController) historyController.abort();
            if (!symbol) return;
            const controller = new AbortController();
            historyController = controller;
            const timeout = window.setTimeout(() => controller.abort(), 15000);
            if (ids.chartEmpty) {
                ids.chartEmpty.textContent = 'Loading price history…';
                ids.chartEmpty.hidden = false;
            }
            try {
                const data = await StockSim.request(`/api/stocks/${encodeURIComponent(symbol)}/history?limit=200`, { signal: controller.signal });
                if (requestNo !== state.activeHistoryRequest) return;
                state.history = Array.isArray(data) ? data : [];
                if (ids.chartEmpty) ids.chartEmpty.textContent = 'No simulated price history in this timeframe. Try All.';
                renderChart();
            } catch (err) {
                if (requestNo !== state.activeHistoryRequest) return;
                state.history = [];
                renderChart();
                if (ids.chartEmpty) ids.chartEmpty.textContent = 'Could not load simulated price history.';
                marketNotice(err.message || 'Chart unavailable.', true);
            } finally { window.clearTimeout(timeout); }
        }

        function renderOrders() {
            if (!ids.ordersBody) return;
            const signature = JSON.stringify(state.orders);
            if (signature === ordersSignature) return;
            ordersSignature = signature;
            ids.ordersBody.replaceChildren();
            const orders = state.orders.slice().sort((a, b) => {
                const timeDiff = new Date(b.createdAt).getTime() - new Date(a.createdAt).getTime();
                return timeDiff || num(b.id) - num(a.id);
            }).slice(0, 8);
            if (ids.ordersEmpty) ids.ordersEmpty.hidden = orders.length !== 0;
            if (ids.ordersWrap) ids.ordersWrap.hidden = orders.length === 0;
            orders.forEach(o => {
                const tr = el('tr');
                const stock = el('td');
                const pick = el('button', 'market-holding-link', o.symbol);
                pick.type = 'button';
                pick.setAttribute('aria-label', 'Select stock ' + o.symbol);
                pick.addEventListener('click', () => selectStock(o.symbol));
                stock.append(pick, el('small', 'market-cell-note', safeDate(o.createdAt)));
                tr.append(
                    stock,
                    el('td', o.side === 'BUY' ? 'is-gain side-tag' : 'is-loss side-tag', o.side),
                    el('td', 'r num', String(o.quantity)),
                    el('td', 'r num', fmt(o.executionPrice ?? o.quotedPrice)),
                    el('td', 'r', o.status)
                );
                ids.ordersBody.appendChild(tr);
            });
        }

        function setSide(side) {
            if (side !== 'BUY' && side !== 'SELL') return;
            state.side = side;
            if (ids.orderSide) ids.orderSide.value = side;
            document.querySelectorAll('[data-market-side]').forEach(btn => {
                const active = btn.dataset.marketSide === side;
                btn.classList.toggle('is-active', active);
                btn.setAttribute('aria-pressed', String(active));
            });
            if (ids.orderSubmit) {
                ids.orderSubmit.textContent = side === 'BUY' ? 'Place BUY order' : 'Place SELL order';
                ids.orderSubmit.classList.toggle('btn-buy', side === 'BUY');
                ids.orderSubmit.classList.toggle('btn-sell', side === 'SELL');
            }
            updateEstimate();
        }

        function orderFormData() {
            const quantity = Number(ids.orderQty.value);
            if (!Number.isSafeInteger(quantity) || quantity < 1 || quantity > 100000) throw new Error('Enter 1–100,000 whole shares.');
            if (!state.symbol || !selectedStock()) throw new Error('Select a stock first.');
            return { symbol: state.symbol, side: state.side, quantity };
        }

        function updateEstimate() {
            const stock = selectedStock();
            const quantity = Number(ids.orderQty?.value);
            const valid = stock && Number.isSafeInteger(quantity) && quantity > 0 && quantity <= 100000;
            const estimate = valid ? Number(stock.currentPrice) * quantity : null;
            setText(ids.orderEstimated, valid ? fmt(estimate) : '—');
            setText(ids.orderBalance, state.portfolio ? fmt(state.portfolio.walletBalance) : '—');
            if (state.portfolio && ids.cash) setText(ids.cash, fmt(state.portfolio.walletBalance));
            setText(ids.orderHeld, String(selectedHolding()?.quantity || 0));
            if (ids.orderSubmit) ids.orderSubmit.disabled = !valid || state.submitting || !state.identityReady;
        }

        function generateUUID() {
            if (globalThis.crypto?.randomUUID) return crypto.randomUUID();
            if (!globalThis.crypto?.getRandomValues) throw new Error('Secure browser context required to generate an order ID.');
            const bytes = crypto.getRandomValues(new Uint8Array(16));
            bytes[6] = (bytes[6] & 15) | 64; bytes[8] = (bytes[8] & 63) | 128;
            return [...bytes].map((byte, i) => [4, 6, 8, 10].includes(i) ? '-' + byte.toString(16).padStart(2, '0') : byte.toString(16).padStart(2, '0')).join('');
        }

        async function reconcilePending(allowPendingRetry) {
            if (!state.pending) return false;
            const pendingId = state.pending.id;
            const orders = await StockSim.request('/api/orders');
            if (Array.isArray(orders)) {
                state.orders = orders;
                renderOrders();
                const found = orders.find(o => o.clientOrderId === pendingId);
                if (found) {
                    if (found.status === 'EXECUTED' || found.status === 'REJECTED' || found.status === 'CANCELLED') {
                        feedback(`${found.side} ${found.quantity} ${found.symbol}: order ${found.status}. No duplicate submitted.`, found.status === 'EXECUTED');
                        if (state.pending?.id === pendingId) savePending(null);
                        if (ids.orderRetry) ids.orderRetry.hidden = true;
                        await refreshSettledAccounts();
                        return true;
                    }
                    if (found.status === 'PENDING') {
                        if (allowPendingRetry) return false;
                        feedback(`${found.side} ${found.quantity} ${found.symbol}: order is PENDING. Click Retry to resume or check status.`, false);
                        if (ids.orderRetry) ids.orderRetry.hidden = false;
                        return true;
                    }
                }
            }
            return false;
        }

        async function submitOrder(event) {
            event.preventDefault();
            if (state.submitting || !state.identityReady) return;
            let details;
            try { details = orderFormData(); } catch (err) { feedback(err.message, false); return; }
            const stock = selectedStock();
            const display = `${details.side} ${details.quantity} ${details.symbol} at an estimated ${fmt(num(stock.currentPrice) * details.quantity)}`;
            if (!window.confirm(`${display}?\n\nFinal price is determined by the server. This is a virtual order only.`)) return;
            state.submitting = true;
            updateEstimate();
            if (ids.orderRetry) ids.orderRetry.hidden = true;
            feedback('Submitting your simulated order…', true);
            let hadExistingPending = Boolean(state.pending);
            try {
                const fingerprint = `${details.side}|${details.symbol}|${details.quantity}`;
                if (state.pending && state.pending.fingerprint !== fingerprint) {
                    if (await reconcilePending(false)) {
                        feedback('Previous order status reconciled. Review and submit your new order.', true);
                        return;
                    }
                    throw new Error('A previous order is unresolved. Restore its details and retry before changing your order.');
                }
                if (state.pending && await reconcilePending(true)) return;
                if (!state.pending) savePending({ id: generateUUID(), fingerprint });
                const result = await StockSim.request(details.side === 'BUY' ? '/api/orders/buy' : '/api/orders/sell', {
                    method: 'POST',
                    body: JSON.stringify({ clientOrderId: state.pending.id, symbol: details.symbol, quantity: details.quantity })
                });
                if (!result || !result.status) throw new Error('Order status was not returned. Check previous order before retrying.');
                if (result.status === 'EXECUTED') {
                    savePending(null);
                    feedback(`${details.side} ${details.quantity} ${details.symbol}: EXECUTED. Portfolio updated.`, true);
                } else if (result.status === 'REJECTED') {
                    savePending(null);
                    feedback(`${details.side} ${details.quantity} ${details.symbol}: REJECTED.`, false);
                } else {
                    savePending(null);
                    feedback(`${details.side} ${details.quantity} ${details.symbol}: ${result.status}. Order recorded; check status for execution.`, true);
                }
                await Promise.allSettled([refreshSettledAccounts(), loadStocks(true)]);
            } catch (err) {
                const isServerRejected = Boolean(err.body && err.body.status === 'REJECTED');
                const isInitialValidationReject = !hadExistingPending && (err.status === 400 || err.status === 404);
                if (isServerRejected || isInitialValidationReject) {
                    savePending(null);
                    if (isServerRejected) {
                        await Promise.allSettled([refreshSettledAccounts(), loadStocks(true)]);
                    }
                }
                feedback(err.message || 'Could not confirm the order. Review recent orders before trying again.', false);
                if (ids.orderRetry) ids.orderRetry.hidden = !state.pending;
            } finally {
                state.submitting = false;
                updateEstimate();
            }
        }

        function refreshAccounts() {
            if (accountsRequest) return accountsRequest;
            accountsRequest = loadAccounts().finally(() => { accountsRequest = null; });
            return accountsRequest;
        }

        async function refreshSettledAccounts() {
            // An in-flight poll may contain a snapshot from before the financial mutation.
            if (accountsRequest) await accountsRequest;
            await refreshAccounts();
        }

        async function loadAccounts() {
            const responses = await Promise.allSettled([StockSim.request('/api/portfolio'), StockSim.request('/api/orders')]);
            if (responses[0].status === 'fulfilled') {
                state.portfolio = responses[0].value;
                updateEstimate();
                if (ids.portfolioError) ids.portfolioError.hidden = true;
            } else if (ids.portfolioError) {
                ids.portfolioError.textContent = 'Could not refresh portfolio balance: ' + responses[0].reason.message;
                ids.portfolioError.hidden = false;
            }
            if (responses[1].status === 'fulfilled' && Array.isArray(responses[1].value)) {
                state.orders = responses[1].value;
                renderOrders();
            } else if (responses[1].status === 'rejected') {
                marketNotice('Recent orders could not be loaded.', true);
            }
        }

        async function loadStocks(preserveSelection) {
            const data = await StockSim.request('/api/stocks');
            if (!Array.isArray(data)) throw new Error('The server returned an unexpected stock catalog.');
            state.stocks = data.filter(s => s && typeof s.symbol === 'string');
            const previous = state.symbol;
            if (state.stocks.length) {
                let preferred;
                if (!state.urlSymbolApplied && initialUrlSymbol && state.stocks.some(s => s.symbol === initialUrlSymbol)) {
                    preferred = initialUrlSymbol;
                    state.urlSymbolApplied = true;
                } else if (preserveSelection && state.stocks.some(s => s.symbol === previous)) {
                    preferred = previous;
                } else {
                    preferred = state.stocks.some(s => s.symbol === 'INFY') ? 'INFY' : state.stocks[0].symbol;
                }
                if (state.symbol === preferred) {
                    renderMarketList(); renderSelection();
                    await loadHistory();
                } else {
                    selectStock(preferred);
                }
            } else {
                state.symbol = null; state.history = []; ++state.activeHistoryRequest;
                if (historyController) historyController.abort();
                renderMarketList(); renderSelection(); renderChart();
            }
            setText(ids.status, `Simulated stock catalog · ${state.stocks.length} symbols`);
            if (state.stocks.length) clearMarketNotice();
        }

        async function refreshAll() {
            if (refreshInProgress || state.submitting || !state.alive) return;
            refreshInProgress = true;
            if (ids.refresh) ids.refresh.disabled = true;
            try {
                const results = await Promise.allSettled([loadStocks(true), refreshAccounts()]);
                if (results[0].status === 'rejected') {
                    setText(ids.status, 'Market connection unavailable');
                    marketNotice('Could not load simulated stocks: ' + results[0].reason.message, true);
                }
            } finally {
                refreshInProgress = false;
                if (ids.refresh) ids.refresh.disabled = false;
            }
        }

        if (ids.search) {
            ids.search.addEventListener('input', () => {
                window.clearTimeout(searchTimer);
                searchTimer = window.setTimeout(renderMarketList, 120);
            });
        }
        if (ids.orderQty) ids.orderQty.addEventListener('input', updateEstimate);
        if (ids.orderForm) ids.orderForm.addEventListener('submit', submitOrder);
        if (ids.orderRetry) {
            ids.orderRetry.addEventListener('click', async () => {
                try {
                    if (await reconcilePending()) return;
                    feedback('No matching order found yet. Retry the exact same order details to reuse its order ID.', false);
                } catch (err) { feedback('Could not verify previous order: ' + err.message, false); }
            });
        }
        document.querySelectorAll('[data-market-side]').forEach(btn => {
            btn.addEventListener('click', () => setSide(btn.dataset.marketSide));
        });
        document.querySelectorAll('[data-market-range]').forEach(btn => {
            btn.addEventListener('click', () => {
                state.range = btn.dataset.marketRange;
                document.querySelectorAll('[data-market-range]').forEach(b => {
                    const active = b.dataset.marketRange === state.range;
                    b.classList.toggle('is-active', active);
                    b.setAttribute('aria-pressed', String(active));
                });
                renderChart();
            });
        });
        if (ids.refresh) ids.refresh.addEventListener('click', refreshAll);
        document.addEventListener('walletchange', refreshSettledAccounts);
        document.addEventListener('visibilitychange', () => { if (!document.hidden) refreshAll(); });
        window.addEventListener('focus', () => { if (!document.hidden) refreshAll(); });
        document.addEventListener('themechange', renderChart);
        setSide('BUY');
        updateEstimate();

        StockSim.currentUser.then(user => {
            if (!user) return;
            pendingStorageKey = 'stocksim.pendingOrder.' + user.id;
            try {
                const pending = JSON.parse(sessionStorage.getItem(pendingStorageKey));
                if (pending && typeof pending.id === 'string' && typeof pending.fingerprint === 'string') savePending(pending);
            } catch (_) {}
            state.identityReady = true;
            updateEstimate();
            if (state.pending) feedback('A previous order needs verification. Check previous order before placing another.', false);
            refreshAll();
        });

        let pollId = window.setInterval(() => { if (!document.hidden) refreshAll(); }, POLL_MS);
        window.addEventListener('pagehide', () => { state.alive = false; window.clearInterval(pollId); });
        window.addEventListener('pageshow', event => {
            if (!event.persisted) return;
            state.alive = true;
            pollId = window.setInterval(() => { if (!document.hidden) refreshAll(); }, POLL_MS);
            refreshAll();
        });
    });
}());

/* StockSim Portfolio & Performance viewer.
 * Fetches authoritative server data from /api/portfolio and /api/orders.
 */
(function () {
    'use strict';
    document.addEventListener('DOMContentLoaded', function () {
        const portfolioPanel = document.getElementById('portfolio-panel');
        if (!portfolioPanel) return;

        const $ = (id) => document.getElementById(id);
        const fmt = StockSim.formatINR;
        const num = (v) => Number(v) || 0;

        const ids = {
            equity: $('live-equity'), cash: $('user-balance'),
            invested: $('live-invested'), pnl: $('live-pnl'),
            realized: $('live-realized'), unrealized: $('live-unrealized'),
            positions: $('live-positions'),
            holdingsBody: $('live-holdings-body'), holdingsEmpty: $('live-holdings-empty'),
            holdingsWrap: $('portfolio-holdings-table-wrap'), holdingsHint: $('portfolio-holdings-scroll-hint'),
            ordersBody: $('live-orders-body'), ordersEmpty: $('live-orders-empty'),
            ordersWrap: $('portfolio-orders-table-wrap'), ordersHint: $('portfolio-orders-scroll-hint'),
            portfolioError: $('portfolio-loading-error'),
            banner: $('portfolio-banner'),
            refresh: $('portfolio-refresh')
        };

        let refreshInProgress = false;
        let alive = true;
        let portfolioSignature = '';
        let ordersSignature = '';
        const POLL_MS = 15000;

        function el(tag, className, text) {
            const node = document.createElement(tag);
            if (className) node.className = className;
            if (text !== undefined) node.textContent = String(text);
            return node;
        }

        function safeDate(value) {
            if (!value) return 'Not available';
            const dt = new Date(value);
            return Number.isNaN(dt.getTime()) ? 'Not available' : dt.toLocaleString('en-IN', { dateStyle: 'medium', timeStyle: 'short' });
        }

        function setText(node, value) {
            if (node && (node.textContent !== value || node.firstElementChild)) node.textContent = value;
        }

        function pnlClass(value) {
            const v = num(value);
            return v > 0 ? 'is-gain' : v < 0 ? 'is-loss' : '';
        }

        function banner(msg, isBad) {
            if (!ids.banner) return;
            ids.banner.textContent = msg;
            ids.banner.className = 'market-banner' + (isBad ? ' is-bad' : '');
            ids.banner.hidden = false;
        }
        function clearBanner() { if (ids.banner) ids.banner.hidden = true; }

        function renderPortfolio(p) {
            if (!p) return;
            const { generatedAt, ...snapshot } = p;
            const sig = JSON.stringify(snapshot);
            if (sig === portfolioSignature) return;
            portfolioSignature = sig;

            setText(ids.equity, fmt(p.totalAccountEquity));
            setText(ids.cash, fmt(p.walletBalance));
            setText(ids.invested, fmt(p.totalInvestedValue));
            setText(ids.pnl, fmt(p.totalPnl));
            if (ids.pnl) ids.pnl.className = 'metric-value num ' + pnlClass(p.totalPnl);
            setText(ids.realized, fmt(p.totalRealizedPnl));
            if (ids.realized) ids.realized.className = 'num ' + pnlClass(p.totalRealizedPnl);
            setText(ids.unrealized, fmt(p.totalUnrealizedPnl));
            if (ids.unrealized) ids.unrealized.className = 'num ' + pnlClass(p.totalUnrealizedPnl);

            const open = (p.holdings || []).filter(h => num(h.quantity) > 0);
            setText(ids.positions, String(open.length));

            if (ids.holdingsBody) {
                ids.holdingsBody.replaceChildren();
                if (ids.holdingsEmpty) ids.holdingsEmpty.hidden = open.length !== 0;
                if (ids.holdingsWrap) ids.holdingsWrap.hidden = open.length === 0;
                if (ids.holdingsHint) ids.holdingsHint.hidden = open.length === 0;

                open.forEach(h => {
                    const tr = el('tr');
                    const stockCell = el('td');
                    const symLink = el('a', 'market-holding-link', h.symbol);
                    symLink.href = `/market.html?symbol=${encodeURIComponent(h.symbol)}`;
                    stockCell.append(symLink, el('small', 'market-cell-note', h.companyName || ''));

                    const currentPrice = h.currentPrice != null ? Number(h.currentPrice) : num(h.averageCost);
                    const currentValue = h.currentMarketValue != null ? Number(h.currentMarketValue) : (currentPrice * num(h.quantity));

                    const qtyCell = el('td', 'r num', String(h.quantity));
                    const avgCostCell = el('td', 'r num', fmt(h.averageCost));
                    const currentPriceCell = el('td', 'r num', fmt(currentPrice));
                    const currentValueCell = el('td', 'r num', fmt(currentValue));
                    const unrealizedCell = el('td', 'r num ' + pnlClass(h.unrealizedPnl), fmt(h.unrealizedPnl));

                    const actionCell = el('td', 'r');
                    const tradeLink = el('a', 'btn btn-secondary btn-sm', 'Trade');
                    tradeLink.href = `/market.html?symbol=${encodeURIComponent(h.symbol)}`;
                    actionCell.appendChild(tradeLink);

                    tr.append(stockCell, qtyCell, avgCostCell, currentPriceCell, currentValueCell, unrealizedCell, actionCell);
                    ids.holdingsBody.appendChild(tr);
                });
            }
        }

        function renderOrders(orders) {
            if (!ids.ordersBody || !Array.isArray(orders)) return;
            const sig = JSON.stringify(orders);
            if (sig === ordersSignature) return;
            ordersSignature = sig;

            ids.ordersBody.replaceChildren();
            const sorted = orders.slice().sort((a, b) => {
                const diff = new Date(b.createdAt).getTime() - new Date(a.createdAt).getTime();
                return diff || num(b.id) - num(a.id);
            });

            if (ids.ordersEmpty) ids.ordersEmpty.hidden = sorted.length !== 0;
            if (ids.ordersWrap) ids.ordersWrap.hidden = sorted.length === 0;
            if (ids.ordersHint) ids.ordersHint.hidden = sorted.length === 0;

            sorted.forEach(o => {
                const tr = el('tr');
                const timeCell = el('td', 'nowrap', safeDate(o.createdAt));

                const stockCell = el('td');
                const stockLink = el('a', 'market-holding-link', o.symbol);
                stockLink.href = `/market.html?symbol=${encodeURIComponent(o.symbol)}`;
                stockCell.appendChild(stockLink);

                const sideCell = el('td', o.side === 'BUY' ? 'is-gain side-tag' : 'is-loss side-tag', o.side);
                const qtyCell = el('td', 'r num', String(o.quantity));
                const priceVal = o.executionPrice ?? o.quotedPrice;
                const priceCell = el('td', 'r num', fmt(priceVal));
                const totalVal = num(o.quantity) * num(priceVal);
                const valueCell = el('td', 'r num', fmt(totalVal));

                const statusCell = el('td', 'r');
                const statusClass = o.status === 'EXECUTED' ? 'status-pill status-pill-ok' :
                    (o.status === 'REJECTED' || o.status === 'CANCELLED') ? 'status-pill status-pill-bad' : 'status-pill';
                statusCell.appendChild(el('span', statusClass, o.status));

                const idCell = el('td');
                idCell.appendChild(el('span', 'market-cell-note num', (o.clientOrderId || String(o.id || '')).slice(0, 12)));

                tr.append(timeCell, stockCell, sideCell, qtyCell, priceCell, valueCell, statusCell, idCell);
                ids.ordersBody.appendChild(tr);
            });
        }

        async function refreshPortfolioData() {
            if (refreshInProgress || !alive) return;
            refreshInProgress = true;
            if (ids.refresh) ids.refresh.disabled = true;

            try {
                const [pRes, oRes] = await Promise.allSettled([
                    StockSim.request('/api/portfolio'),
                    StockSim.request('/api/orders')
                ]);

                if (pRes.status === 'fulfilled') {
                    renderPortfolio(pRes.value);
                    if (ids.portfolioError) ids.portfolioError.hidden = true;
                } else if (ids.portfolioError) {
                    ids.portfolioError.textContent = 'Could not load portfolio: ' + pRes.reason.message;
                    ids.portfolioError.hidden = false;
                }

                if (oRes.status === 'fulfilled') {
                    renderOrders(oRes.value);
                    clearBanner();
                } else {
                    banner('Could not load order history: ' + oRes.reason.message, true);
                }
            } catch (err) {
                banner(err.message || 'Error updating portfolio data.', true);
            } finally {
                refreshInProgress = false;
                if (ids.refresh) ids.refresh.disabled = false;
            }
        }

        if (ids.refresh) ids.refresh.addEventListener('click', refreshPortfolioData);
        document.addEventListener('walletchange', refreshPortfolioData);
        document.addEventListener('visibilitychange', () => { if (!document.hidden) refreshPortfolioData(); });
        window.addEventListener('focus', () => { if (!document.hidden) refreshPortfolioData(); });

        StockSim.currentUser.then(user => {
            if (user) refreshPortfolioData();
        });

        let pollId = window.setInterval(() => { if (!document.hidden) refreshPortfolioData(); }, POLL_MS);
        window.addEventListener('pagehide', () => { alive = false; window.clearInterval(pollId); });
        window.addEventListener('pageshow', event => {
            if (!event.persisted) return;
            alive = true;
            pollId = window.setInterval(() => { if (!document.hidden) refreshPortfolioData(); }, POLL_MS);
            refreshPortfolioData();
        });
    });
}());

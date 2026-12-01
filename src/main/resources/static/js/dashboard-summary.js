/* Dashboard summary: lightweight overview of portfolio and recent activity for dashboard.html */
(function () {
    'use strict';
    document.addEventListener('DOMContentLoaded', function () {
        var shell = document.getElementById('app-shell');
        var holdingsBody = document.getElementById('dash-holdings-body');
        if (!shell || !holdingsBody) return;

        var fmt = StockSim.formatINR;
        var num = function (v) { return Number(v) || 0; };
        var loading = false;

        function el(tag, cls, text) {
            var n = document.createElement(tag);
            if (cls) n.className = cls;
            if (text !== undefined) n.textContent = String(text);
            return n;
        }
        function setText(id, val) {
            var node = document.getElementById(id);
            if (node && (node.textContent !== val || node.firstElementChild)) node.textContent = val;
        }
        function safeDate(value) {
            if (!value) return '';
            var d = new Date(value);
            return isNaN(d.getTime()) ? '' : d.toLocaleString('en-IN', { dateStyle: 'medium', timeStyle: 'short' });
        }

        function pnlClass(v) {
            var n = num(v);
            return n > 0 ? 'is-gain' : n < 0 ? 'is-loss' : '';
        }

        function renderPortfolio(p) {
            if (!p) return;
            setText('user-balance', fmt(p.walletBalance));
            setText('dash-invested', fmt(p.totalInvestedValue));
            setText('dash-pnl', fmt(p.totalPnl));
            setText('dash-equity', fmt(p.totalAccountEquity));
            setText('dash-realized', fmt(p.totalRealizedPnl));
            setText('dash-unrealized', fmt(p.totalUnrealizedPnl));

            var pnlEl = document.getElementById('dash-pnl');
            if (pnlEl) pnlEl.className = 'num ' + pnlClass(p.totalPnl);
            var realEl = document.getElementById('dash-realized');
            if (realEl) realEl.className = 'num ' + pnlClass(p.totalRealizedPnl);
            var unrealEl = document.getElementById('dash-unrealized');
            if (unrealEl) unrealEl.className = 'num ' + pnlClass(p.totalUnrealizedPnl);

            var open = (p.holdings || []).filter(function (h) { return num(h.quantity) > 0; });
            setText('dash-positions', String(open.length));

            var empty = document.getElementById('dash-holdings-empty');
            var tableWrap = document.getElementById('dash-holdings-table-wrap');
            holdingsBody.replaceChildren();
            if (empty) empty.hidden = open.length > 0;
            if (tableWrap) tableWrap.hidden = open.length === 0;
            open.slice(0, 5).forEach(function (h) {
                var tr = el('tr');
                var stockTd = el('td');
                var link = el('a', 'market-holding-link', h.symbol);
                link.href = '/market.html?symbol=' + encodeURIComponent(h.symbol);
                stockTd.append(link, el('small', 'market-cell-note', h.companyName || ''));

                tr.append(
                    stockTd,
                    el('td', 'r num', String(h.quantity)),
                    el('td', 'r num', fmt(h.averageCost)),
                    el('td', 'r num ' + pnlClass(h.unrealizedPnl), fmt(h.unrealizedPnl))
                );
                holdingsBody.appendChild(tr);
            });
        }

        function renderOrders(orders) {
            if (!Array.isArray(orders)) return;
            var body = document.getElementById('dash-orders-body');
            var empty = document.getElementById('dash-orders-empty');
            var tableWrap = document.getElementById('dash-orders-table-wrap');
            if (!body) return;
            var sorted = orders.slice().sort(function (a, b) {
                return (new Date(b.createdAt).getTime() - new Date(a.createdAt).getTime()) || (num(b.id) - num(a.id));
            }).slice(0, 5);
            body.replaceChildren();
            if (empty) empty.hidden = sorted.length > 0;
            if (tableWrap) tableWrap.hidden = sorted.length === 0;
            sorted.forEach(function (o) {
                var tr = el('tr');
                var stock = el('td');
                var link = el('a', 'market-holding-link', o.symbol);
                link.href = '/market.html?symbol=' + encodeURIComponent(o.symbol);
                stock.append(link, el('small', 'market-cell-note', safeDate(o.createdAt)));
                tr.append(
                    stock,
                    el('td', o.side === 'BUY' ? 'is-gain side-tag' : 'is-loss side-tag', o.side),
                    el('td', 'r num', String(o.quantity)),
                    el('td', 'r num', fmt(o.executionPrice != null ? o.executionPrice : o.quotedPrice)),
                    el('td', 'r', o.status)
                );
                body.appendChild(tr);
            });
        }

        function loadSummary() {
            if (loading) return;
            loading = true;
            Promise.allSettled([StockSim.request('/api/portfolio'), StockSim.request('/api/orders')])
                .then(function (results) {
                    var errEl = document.getElementById('dash-error');
                    if (results[0].status === 'fulfilled') {
                        renderPortfolio(results[0].value);
                        if (errEl) errEl.hidden = true;
                    } else if (errEl) {
                        errEl.textContent = 'Could not load portfolio summary: ' + results[0].reason.message;
                        errEl.hidden = false;
                    }
                    if (results[1].status === 'fulfilled') {
                        renderOrders(results[1].value);
                    }
                })
                .finally(function () { loading = false; });
        }

        StockSim.currentUser.then(function (user) {
            if (user) loadSummary();
        });
        document.addEventListener('visibilitychange', function () { if (!document.hidden) loadSummary(); });
        window.addEventListener('focus', function () { if (!document.hidden) loadSummary(); });
    });
}());

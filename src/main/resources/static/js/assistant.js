/* Read-only AI Trading Assistant chat experience on assistant.html.
   Endpoints: POST /api/assistant/chat (CSRF protected).
   Security: Strictly DOM-node creation via textContent / createTextNode — NEVER uses innerHTML,
   insertAdjacentHTML, eval, or HTML parsing, keeping raw HTML inert and preventing XSS. */
document.addEventListener('DOMContentLoaded', function () {
    var panel = document.getElementById('assistant-panel');
    if (!panel) return;

    var welcomeEl = document.getElementById('assistant-welcome');
    var messagesEl = document.getElementById('assistant-messages');
    var startersBarEl = document.getElementById('assistant-starters-bar');
    var formEl = document.getElementById('assistant-form');
    var inputEl = document.getElementById('assistant-input');
    var sendBtn = document.getElementById('assistant-send');
    var newBtn = document.getElementById('assistant-new-btn');
    var capToggleBtn = document.getElementById('assistant-cap-toggle');
    var capPanelEl = document.getElementById('assistant-capabilities');
    var scrollBtn = document.getElementById('assistant-scroll-btn');
    var copyStatusEl = document.getElementById('assistant-copy-status');
    var charCountEl = document.getElementById('assistant-char-count');
    var loadingEl = document.getElementById('assistant-loading');
    var errorEl = document.getElementById('assistant-error');
    var starterBtns = panel.querySelectorAll('[data-assistant-prompt]');

    var TOOL_LABELS = {
        get_wallet_balance: 'Wallet Balance',
        get_portfolio: 'Portfolio',
        get_holdings: 'Holdings',
        get_order_history: 'Order History',
        get_stock_information: 'Stock Information',
        preview_trade_proposal: 'Trade Preview'
    };

    var MAX_CHARS = 4000;
    var conversationId = null;
    var conversationGeneration = 0;
    var busy = false;
    var hasMessages = false;
    var isComposing = false;
    var activeReveal = null;

    function prefersReducedMotion() {
        return Boolean(window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches);
    }

    function stopActiveReveal(completeFirst) {
        if (!activeReveal) return;
        var current = activeReveal;
        activeReveal = null;
        if (completeFirst) current.finish();
        else current.cancel();
    }

    function csrf() {
        var m = document.cookie.match(/(?:^|;\s*)XSRF-TOKEN=([^;]+)/);
        return m ? decodeURIComponent(m[1]) : '';
    }

    function showError(msg) {
        errorEl.textContent = msg;
        errorEl.hidden = false;
    }

    function clearError() {
        errorEl.textContent = '';
        errorEl.hidden = true;
    }

    function setBusy(state) {
        busy = state;
        inputEl.disabled = state;
        sendBtn.disabled = state;
        newBtn.disabled = state;
        loadingEl.hidden = !state;
        starterBtns.forEach(function (b) { b.disabled = state; });
    }

    function updateThreadView() {
        if (welcomeEl) welcomeEl.hidden = hasMessages;
        if (messagesEl) messagesEl.hidden = !hasMessages;
        if (startersBarEl) startersBarEl.hidden = !hasMessages;
        if (!hasMessages && scrollBtn) scrollBtn.hidden = true;
    }

    function autoResizeInput() {
        if (!inputEl) return;
        inputEl.style.height = 'auto';
        inputEl.style.height = Math.min(inputEl.scrollHeight, 160) + 'px';
        if (charCountEl) {
            var len = inputEl.value.length;
            charCountEl.textContent = len + ' / ' + MAX_CHARS;
            charCountEl.hidden = len < 3000;
            charCountEl.classList.toggle('is-near', len >= 3800);
        }
    }

    function isNearBottom() {
        if (!messagesEl) return true;
        return messagesEl.scrollHeight - messagesEl.scrollTop - messagesEl.clientHeight <= 100;
    }

    function updateScrollButton() {
        if (!scrollBtn || !messagesEl || !hasMessages) return;
        var hasOverflow = messagesEl.scrollHeight > messagesEl.clientHeight + 24;
        var shouldShow = hasOverflow && !isNearBottom();
        scrollBtn.hidden = !shouldShow;
        scrollBtn.classList.toggle('is-visible', shouldShow);
    }

    function scrollToLatest(force) {
        if (!messagesEl) return;
        if (force || isNearBottom()) {
            messagesEl.scrollTop = messagesEl.scrollHeight;
        }
        updateScrollButton();
    }

    /* ---------- Safe DOM-only Markdown Renderer ---------- */

    function appendInlineNodes(target, line, depth) {
        var d = depth || 0;
        var pattern = /(\*\*\*[^*\n]+\*\*\*|\*\*[^*\n]+\*\*|(?:^|(?<=[\s(]))__[^_\n]+__(?=$|[\s.,:;!?)\]])|`[^`\n]+`|\*[^*\n]+\*|(?:^|(?<=[\s(]))_[^_\n]+_(?=$|[\s.,:;!?)\]]))/g;
        var lastIndex = 0;
        var match;
        while ((match = pattern.exec(line)) !== null) {
            if (match.index > lastIndex) {
                target.appendChild(document.createTextNode(line.slice(lastIndex, match.index)));
            }
            var token = match[0];
            if (token.startsWith('***') && token.endsWith('***') && token.length > 6) {
                var strongBi = document.createElement('strong');
                var emBi = document.createElement('em');
                if (d < 2) appendInlineNodes(emBi, token.slice(3, -3), d + 1);
                else emBi.textContent = token.slice(3, -3);
                strongBi.appendChild(emBi);
                target.appendChild(strongBi);
            } else if ((token.startsWith('**') && token.endsWith('**')) || (token.startsWith('__') && token.endsWith('__'))) {
                var strong = document.createElement('strong');
                var innerBold = token.slice(2, -2);
                if (d < 2) appendInlineNodes(strong, innerBold, d + 1);
                else strong.textContent = innerBold;
                target.appendChild(strong);
            } else if (token.startsWith('`') && token.endsWith('`')) {
                var code = document.createElement('code');
                code.textContent = token.slice(1, -1);
                target.appendChild(code);
            } else if ((token.startsWith('*') && token.endsWith('*')) || (token.startsWith('_') && token.endsWith('_'))) {
                var em = document.createElement('em');
                var innerEm = token.slice(1, -1);
                if (d < 2) appendInlineNodes(em, innerEm, d + 1);
                else em.textContent = innerEm;
                target.appendChild(em);
            }
            lastIndex = pattern.lastIndex;
        }
        if (lastIndex < line.length) {
            target.appendChild(document.createTextNode(line.slice(lastIndex)));
        }
    }

    function splitTableRow(line) {
        var trimmed = line.trim();
        if (trimmed.startsWith('|')) trimmed = trimmed.slice(1);
        if (trimmed.endsWith('|') && !trimmed.endsWith('\\|')) trimmed = trimmed.slice(0, -1);
        var cells = [];
        var current = '';
        for (var i = 0; i < trimmed.length; i++) {
            var ch = trimmed[i];
            if (ch === '\\' && i + 1 < trimmed.length && trimmed[i + 1] === '|') {
                current += '|';
                i++;
            } else if (ch === '|') {
                cells.push(current.trim());
                current = '';
            } else {
                current += ch;
            }
        }
        cells.push(current.trim());
        return cells;
    }

    function parseTableSeparator(line) {
        if (!line || line.indexOf('|') === -1) return null;
        var parts = splitTableRow(line);
        if (!parts.length) return null;
        var aligns = [];
        for (var i = 0; i < parts.length; i++) {
            var cell = parts[i].replace(/\s+/g, '');
            if (!/^:?-{2,}:?$/.test(cell)) return null;
            if (cell.startsWith(':') && cell.endsWith(':')) aligns.push('center');
            else if (cell.endsWith(':')) aligns.push('right');
            else if (cell.startsWith(':')) aligns.push('left');
            else aligns.push('');
        }
        return aligns;
    }

    function isNumericCell(value) {
        var clean = String(value || '').replace(/\*\*/g, '').replace(/`/g, '').trim();
        if (!clean) return false;
        return /^[+-]?(?:₹|INR|\$|€|£)?\s*[\d,]+(?:\.\d+)?%?(?:\s*\([+-]?[\d,]+(?:\.\d+)?%\))?$/.test(clean)
            || /^[+-]?[\d,]+(?:\.\d+)?\s*(?:%|shares?)$/i.test(clean);
    }

    function renderMarkdownTable(headerCells, aligns, bodyRows) {
        var wrap = document.createElement('div');
        wrap.className = 'md-table-wrap';
        var table = document.createElement('table');
        table.className = 'md-table';

        var colCount = Math.max(headerCells.length, aligns.length);
        var thead = document.createElement('thead');
        var headTr = document.createElement('tr');
        for (var c = 0; c < colCount; c++) {
            var th = document.createElement('th');
            th.scope = 'col';
            if (aligns[c]) th.className = 'align-' + aligns[c];
            appendInlineNodes(th, headerCells[c] || '');
            headTr.appendChild(th);
        }
        thead.appendChild(headTr);
        table.appendChild(thead);

        if (bodyRows.length) {
            var tbody = document.createElement('tbody');
            bodyRows.forEach(function (row) {
                var tr = document.createElement('tr');
                for (var cIdx = 0; cIdx < colCount; cIdx++) {
                    var td = document.createElement('td');
                    var cellText = row[cIdx] !== undefined ? row[cIdx] : '';
                    var align = aligns[cIdx];
                    if (align) {
                        td.className = 'align-' + align;
                    } else if (isNumericCell(cellText)) {
                        td.className = 'is-num';
                    }
                    appendInlineNodes(td, cellText);
                    tr.appendChild(td);
                }
                tbody.appendChild(tr);
            });
            table.appendChild(tbody);
        }

        wrap.appendChild(table);
        return wrap;
    }

    function appendFormattedText(container, text) {
        var lines = String(text || '').replace(/\r\n/g, '\n').split('\n');
        var i = 0;
        var paragraphLines = [];
        var listEl = null;
        var listTag = null;
        var quoteLines = [];

        function flushParagraph() {
            if (!paragraphLines.length) return;
            var p = document.createElement('p');
            paragraphLines.forEach(function (ln, idx) {
                if (idx > 0) p.appendChild(document.createElement('br'));
                appendInlineNodes(p, ln);
            });
            container.appendChild(p);
            paragraphLines = [];
        }

        function flushList() {
            if (!listEl) return;
            container.appendChild(listEl);
            listEl = null;
            listTag = null;
        }

        function flushQuote() {
            if (!quoteLines.length) return;
            var bq = document.createElement('blockquote');
            bq.className = 'md-quote';
            var p = document.createElement('p');
            quoteLines.forEach(function (ln, idx) {
                if (idx > 0) p.appendChild(document.createElement('br'));
                appendInlineNodes(p, ln);
            });
            bq.appendChild(p);
            container.appendChild(bq);
            quoteLines = [];
        }

        function flushAll() {
            flushParagraph();
            flushList();
            flushQuote();
        }

        while (i < lines.length) {
            var line = lines[i];
            var trimmed = line.trim();

            // Fenced code block
            if (trimmed.startsWith('```')) {
                flushAll();
                var codeLines = [];
                i++;
                while (i < lines.length && !lines[i].trim().startsWith('```')) {
                    codeLines.push(lines[i]);
                    i++;
                }
                if (i < lines.length && lines[i].trim().startsWith('```')) i++;
                var pre = document.createElement('pre');
                pre.className = 'md-code-block';
                var codeEl = document.createElement('code');
                codeEl.textContent = codeLines.join('\n');
                pre.appendChild(codeEl);
                container.appendChild(pre);
                continue;
            }

            if (!trimmed) {
                flushAll();
                i++;
                continue;
            }

            // Markdown table (header line with pipe + valid separator line)
            if (trimmed.indexOf('|') !== -1 && i + 1 < lines.length) {
                var aligns = parseTableSeparator(lines[i + 1]);
                if (aligns) {
                    flushAll();
                    var headerCells = splitTableRow(line);
                    i += 2;
                    var bodyRows = [];
                    while (i < lines.length) {
                        var rowTrim = lines[i].trim();
                        if (!rowTrim || rowTrim.indexOf('|') === -1 || rowTrim.startsWith('```')) break;
                        bodyRows.push(splitTableRow(lines[i]));
                        i++;
                    }
                    container.appendChild(renderMarkdownTable(headerCells, aligns, bodyRows));
                    continue;
                }
            }

            // Horizontal rule
            if (/^([-*_])\1{2,}$/.test(trimmed)) {
                flushAll();
                var hr = document.createElement('hr');
                hr.className = 'md-hr';
                container.appendChild(hr);
                i++;
                continue;
            }

            // Heading (# .. ######)
            var headingMatch = trimmed.match(/^(#{1,6})\s+(.*)$/);
            if (headingMatch) {
                flushAll();
                var level = headingMatch[1].length;
                var tag = level <= 2 ? 'h3' : (level === 3 ? 'h4' : 'h5');
                var h = document.createElement(tag);
                h.className = 'md-heading';
                appendInlineNodes(h, headingMatch[2]);
                container.appendChild(h);
                i++;
                continue;
            }

            // Blockquote
            var quoteMatch = trimmed.match(/^>\s?(.*)$/);
            if (quoteMatch) {
                flushParagraph();
                flushList();
                quoteLines.push(quoteMatch[1]);
                i++;
                continue;
            }
            flushQuote();

            // Ordered or unordered list
            var ulMatch = trimmed.match(/^[-*•]\s+(.*)$/);
            var olMatch = trimmed.match(/^\d+[.)]\s+(.*)$/);
            if (ulMatch || olMatch) {
                flushParagraph();
                var neededTag = ulMatch ? 'ul' : 'ol';
                if (!listEl || listTag !== neededTag) {
                    flushList();
                    listEl = document.createElement(neededTag);
                    listTag = neededTag;
                }
                var li = document.createElement('li');
                appendInlineNodes(li, (ulMatch ? ulMatch[1] : olMatch[1]));
                listEl.appendChild(li);
                i++;
                continue;
            }

            flushList();
            paragraphLines.push(line);
            i++;
        }

        flushAll();
    }

    function announceCopyStatus(msg) {
        if (copyStatusEl) {
            copyStatusEl.textContent = msg;
        }
    }

    function legacyExecCopy(rawText) {
        var ta = document.createElement('textarea');
        ta.value = rawText;
        ta.setAttribute('readonly', '');
        ta.style.position = 'fixed';
        ta.style.opacity = '0';
        document.body.appendChild(ta);
        ta.select();
        var ok = false;
        try { ok = Boolean(document.execCommand('copy')); } catch (e) { ok = false; }
        document.body.removeChild(ta);
        return ok;
    }

    function copyResponseText(btn, rawText) {
        function setCopiedContent() {
            btn.textContent = '';
            var svgNS = 'http://www.w3.org/2000/svg';
            var svg = document.createElementNS(svgNS, 'svg');
            svg.setAttribute('viewBox', '0 0 24 24');
            svg.setAttribute('fill', 'none');
            svg.setAttribute('stroke', 'currentColor');
            svg.setAttribute('stroke-width', '2.4');
            svg.setAttribute('stroke-linecap', 'round');
            svg.setAttribute('stroke-linejoin', 'round');
            svg.setAttribute('aria-hidden', 'true');
            svg.setAttribute('class', 'chat-copy-icon');
            var path = document.createElementNS(svgNS, 'path');
            path.setAttribute('d', 'M20 6 9 17l-5-5');
            svg.appendChild(path);
            btn.appendChild(svg);
            btn.appendChild(document.createTextNode('Copied'));
        }

        function setBtnState(label, cls, announcement) {
            if (cls === 'is-copied') {
                setCopiedContent();
            } else {
                btn.textContent = label;
            }
            btn.classList.remove('is-copied', 'is-copy-failed');
            if (cls) btn.classList.add(cls);
            announceCopyStatus(announcement);
            setTimeout(function () {
                btn.textContent = 'Copy';
                btn.classList.remove('is-copied', 'is-copy-failed');
            }, 1800);
        }

        function handleFailure() {
            if (legacyExecCopy(rawText)) {
                setBtnState('Copied', 'is-copied', 'Assistant response copied to clipboard.');
            } else {
                setBtnState('Copy failed', 'is-copy-failed', 'Could not copy response. Check clipboard permissions.');
            }
        }

        if (navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {
            navigator.clipboard.writeText(rawText)
                .then(function () {
                    setBtnState('Copied', 'is-copied', 'Assistant response copied to clipboard.');
                })
                .catch(handleFailure);
            return;
        }
        handleFailure();
    }

    /* ---------- Authoritative Server-Verified Financial Cards ---------- */

    function formatIndianInteger(digits) {
        if (digits.length <= 3) return digits;
        var lastThree = digits.slice(-3);
        var rest = digits.slice(0, -3);
        return rest.replace(/\B(?=(\d{2})+(?!\d))/g, ',') + ',' + lastThree;
    }

    function formatMoney(val, currency) {
        if (val === null || val === undefined || val === '') return '—';
        var str = String(val).trim();
        var match = str.match(/^([+-])?(\d+)(?:\.(\d+))?$/);
        if (!match) return (currency ? currency + ' ' : '') + str;
        var sign = match[1] === '-' ? '-' : '';
        var intPart = match[2].replace(/^0+(?=\d)/, '');
        var decPart = match[3] !== undefined ? match[3] : '';
        // Preserve full precision beyond 2 decimals if present; pad < 2 decimals to 2.
        if (decPart.length === 0) decPart = '00';
        else if (decPart.length === 1) decPart = decPart + '0';
        var prefix = (!currency || currency === 'INR') ? '₹' : currency + ' ';
        return sign + prefix + formatIndianInteger(intPart) + '.' + decPart;
    }

    function formatSignedMoney(val, currency) {
        if (val === null || val === undefined || val === '') return '—';
        var str = String(val).trim();
        var base = formatMoney(str, currency);
        if (!str.startsWith('-') && /[1-9]/.test(str)) {
            return '+' + base;
        }
        return base;
    }

    function formatTimestamp(ts) {
        if (!ts) return '';
        var d = new Date(ts);
        if (Number.isNaN(d.getTime())) return String(ts);
        return d.toLocaleString('en-IN', { day: '2-digit', month: 'short', hour: '2-digit', minute: '2-digit' });
    }

    function pnlToneClass(val) {
        var n = Number(val);
        if (!Number.isFinite(n) || n === 0) return '';
        return n > 0 ? 'is-gain' : 'is-loss';
    }

    function makeBadge(text, extraClass) {
        var span = document.createElement('span');
        span.className = 'fin-badge' + (extraClass ? ' ' + extraClass : '');
        span.textContent = text;
        return span;
    }

    function makeKv(label, value, toneClass) {
        var box = document.createElement('div');
        box.className = 'fin-kv';
        var lbl = document.createElement('span');
        lbl.className = 'fin-kv-label';
        lbl.textContent = label;
        var val = document.createElement('span');
        val.className = 'fin-kv-val' + (toneClass ? ' ' + toneClass : '');
        val.textContent = value;
        box.appendChild(lbl);
        box.appendChild(val);
        return box;
    }

    function makeCardHeader(title, badges, timestampText) {
        var head = document.createElement('div');
        head.className = 'fin-card-head';
        var left = document.createElement('div');
        left.className = 'fin-card-title-group';
        var strong = document.createElement('strong');
        strong.className = 'fin-card-title';
        strong.textContent = title;
        left.appendChild(strong);
        (badges || []).forEach(function (b) { left.appendChild(b); });
        head.appendChild(left);
        if (timestampText) {
            var timeEl = document.createElement('span');
            timeEl.className = 'fin-card-time';
            timeEl.textContent = 'Snapshot: ' + timestampText;
            head.appendChild(timeEl);
        }
        return head;
    }

    function renderStructuredCard(item) {
        if (!item || !item.kind || !item.data) return null;
        var d = item.data;
        var card = document.createElement('section');
        card.className = 'fin-card' + (item.kind === 'TRADE_PREVIEW' ? ' fin-card-preview' : '');
        card.dataset.kind = item.kind;

        if (item.kind === 'TRADE_PREVIEW') {
            var badges = [makeBadge('Preview only · Not executed', 'fin-badge-preview')];
            if (d.executable === true) badges.push(makeBadge('Executable', 'fin-badge-gain'));
            else if (d.executable === false) badges.push(makeBadge('Blocked', 'fin-badge-loss'));
            card.appendChild(makeCardHeader('Trade Preview', badges, formatTimestamp(d.generatedAt || item.capturedAt)));

            var grid = document.createElement('div');
            grid.className = 'fin-kv-grid';
            var stockLabel = d.symbol ? (d.companyName ? d.symbol + ' (' + d.companyName + ')' : d.symbol) : '—';
            grid.appendChild(makeKv('Stock', stockLabel));
            if (d.side) grid.appendChild(makeKv('Side', d.side));
            if (d.quantity !== undefined && d.quantity !== null) grid.appendChild(makeKv('Quantity', String(d.quantity)));
            if (d.estimatedPrice !== undefined) grid.appendChild(makeKv('Estimated Price', formatMoney(d.estimatedPrice, d.currency)));
            if (d.estimatedTotalAmount !== undefined) grid.appendChild(makeKv('Estimated Total', formatMoney(d.estimatedTotalAmount, d.currency)));
            if (d.currentWalletBalance !== undefined) grid.appendChild(makeKv('Available Balance', formatMoney(d.currentWalletBalance, d.currency)));
            if (d.estimatedBalanceAfter !== undefined && d.estimatedBalanceAfter !== null) {
                grid.appendChild(makeKv('Projected Balance', formatMoney(d.estimatedBalanceAfter, d.currency)));
            }
            if (d.currentHoldingQuantity !== undefined && d.currentHoldingQuantity !== null) {
                grid.appendChild(makeKv('Shares Held', String(d.currentHoldingQuantity)));
            }
            card.appendChild(grid);

            if (d.validationMessage || d.advisoryNotice) {
                var note = document.createElement('p');
                note.className = 'fin-card-note';
                note.textContent = [d.validationMessage, d.advisoryNotice].filter(Boolean).join(' ');
                card.appendChild(note);
            }
            return card;
        }

        if (item.kind === 'WALLET_BALANCE') {
            card.appendChild(makeCardHeader('Wallet Balance', [makeBadge('Server-verified', 'fin-badge-verified')], formatTimestamp(item.capturedAt)));
            var wGrid = document.createElement('div');
            wGrid.className = 'fin-kv-grid';
            wGrid.appendChild(makeKv('Available Virtual Cash', formatMoney(d.balance, d.currency)));
            if (d.currency) wGrid.appendChild(makeKv('Currency', d.currency));
            card.appendChild(wGrid);
            return card;
        }

        if (item.kind === 'PORTFOLIO_SUMMARY') {
            card.appendChild(makeCardHeader('Portfolio Summary', [makeBadge('Server-verified', 'fin-badge-verified')], formatTimestamp(d.generatedAt || item.capturedAt)));
            var pGrid = document.createElement('div');
            pGrid.className = 'fin-kv-grid';
            if (d.totalAccountEquity !== undefined) pGrid.appendChild(makeKv('Total Equity', formatMoney(d.totalAccountEquity, d.currency)));
            if (d.walletBalance !== undefined) pGrid.appendChild(makeKv('Available Cash', formatMoney(d.walletBalance, d.currency)));
            if (d.totalInvestedValue !== undefined) pGrid.appendChild(makeKv('Invested Value', formatMoney(d.totalInvestedValue, d.currency)));
            if (d.totalCurrentMarketValue !== undefined) pGrid.appendChild(makeKv('Market Value', formatMoney(d.totalCurrentMarketValue, d.currency)));
            if (d.totalUnrealizedPnl !== undefined) pGrid.appendChild(makeKv('Unrealized P&L', formatSignedMoney(d.totalUnrealizedPnl, d.currency), pnlToneClass(d.totalUnrealizedPnl)));
            if (d.totalRealizedPnl !== undefined) pGrid.appendChild(makeKv('Realized P&L', formatSignedMoney(d.totalRealizedPnl, d.currency), pnlToneClass(d.totalRealizedPnl)));
            card.appendChild(pGrid);
            return card;
        }

        if (item.kind === 'STOCK_INFORMATION') {
            card.appendChild(makeCardHeader('Simulated Quote', [makeBadge('Server-verified', 'fin-badge-verified')], formatTimestamp(d.lastUpdated || item.capturedAt)));
            var sGrid = document.createElement('div');
            sGrid.className = 'fin-kv-grid';
            var nameLabel = d.symbol ? (d.companyName ? d.symbol + ' · ' + d.companyName : d.symbol) : '—';
            sGrid.appendChild(makeKv('Stock', nameLabel));
            if (d.currentPrice !== undefined) sGrid.appendChild(makeKv('Simulated Price', formatMoney(d.currentPrice, d.currency)));
            if (d.change !== undefined) {
                var pct = d.changePercent !== undefined && d.changePercent !== null ? ' (' + (Number(d.changePercent) > 0 ? '+' : '') + d.changePercent + '%)' : '';
                sGrid.appendChild(makeKv('Last Tick Change', formatSignedMoney(d.change, d.currency) + pct, pnlToneClass(d.change)));
            }
            card.appendChild(sGrid);
            return card;
        }

        if (item.kind === 'HOLDINGS') {
            var hList = Array.isArray(d.holdings) ? d.holdings : [];
            var hBadges = [makeBadge('Server-verified', 'fin-badge-verified')];
            if (item.truncated && item.totalCount) hBadges.push(makeBadge('Showing ' + hList.length + ' of ' + item.totalCount));
            card.appendChild(makeCardHeader('Holdings', hBadges, formatTimestamp(item.capturedAt)));
            if (!hList.length) {
                var emptyH = document.createElement('p');
                emptyH.className = 'fin-card-note';
                emptyH.textContent = 'No open holdings found.';
                card.appendChild(emptyH);
                return card;
            }
            var hWrap = document.createElement('div');
            hWrap.className = 'md-table-wrap';
            var hTable = document.createElement('table');
            hTable.className = 'md-table';
            var hThead = document.createElement('thead');
            var hTr = document.createElement('tr');
            ['Symbol', 'Qty', 'Avg Cost', 'Price', 'Market Value', 'Unrealized P&L'].forEach(function (col, idx) {
                var th = document.createElement('th');
                th.scope = 'col';
                if (idx > 0) th.className = 'align-right';
                th.textContent = col;
                hTr.appendChild(th);
            });
            hThead.appendChild(hTr);
            hTable.appendChild(hThead);
            var hTbody = document.createElement('tbody');
            hList.forEach(function (h) {
                var tr = document.createElement('tr');
                var cells = [
                    { t: h.symbol || '—', num: false },
                    { t: String(h.quantity ?? '—'), num: true },
                    { t: formatMoney(h.averageCost, 'INR'), num: true },
                    { t: formatMoney(h.currentPrice, 'INR'), num: true },
                    { t: formatMoney(h.currentMarketValue, 'INR'), num: true },
                    { t: formatSignedMoney(h.unrealizedPnl, 'INR'), num: true }
                ];
                cells.forEach(function (c) {
                    var td = document.createElement('td');
                    if (c.num) td.className = 'align-right';
                    td.textContent = c.t;
                    tr.appendChild(td);
                });
                hTbody.appendChild(tr);
            });
            hTable.appendChild(hTbody);
            hWrap.appendChild(hTable);
            card.appendChild(hWrap);
            return card;
        }

        if (item.kind === 'ORDER_HISTORY') {
            var oList = Array.isArray(d.orders) ? d.orders : [];
            var oBadges = [makeBadge('Server-verified', 'fin-badge-verified')];
            if (item.truncated && item.totalCount) oBadges.push(makeBadge('Showing ' + oList.length + ' of ' + item.totalCount));
            card.appendChild(makeCardHeader('Order History', oBadges, formatTimestamp(item.capturedAt)));
            if (!oList.length) {
                var emptyO = document.createElement('p');
                emptyO.className = 'fin-card-note';
                emptyO.textContent = 'No orders found for this selection.';
                card.appendChild(emptyO);
                return card;
            }
            var oWrap = document.createElement('div');
            oWrap.className = 'md-table-wrap';
            var oTable = document.createElement('table');
            oTable.className = 'md-table';
            var oThead = document.createElement('thead');
            var oTr = document.createElement('tr');
            ['Side', 'Qty', 'Symbol', 'Price', 'Status', 'Time'].forEach(function (col, idx) {
                var th = document.createElement('th');
                th.scope = 'col';
                if (idx === 1 || idx === 3) th.className = 'align-right';
                th.textContent = col;
                oTr.appendChild(th);
            });
            oThead.appendChild(oTr);
            oTable.appendChild(oThead);
            var oTbody = document.createElement('tbody');
            oList.forEach(function (o) {
                var tr = document.createElement('tr');
                var priceVal = o.executionPrice !== undefined && o.executionPrice !== null ? o.executionPrice : o.quotedPrice;
                var cells = [
                    { t: o.side || '—', num: false },
                    { t: String(o.quantity ?? '—'), num: true },
                    { t: o.symbol || '—', num: false },
                    { t: formatMoney(priceVal, o.currency || 'INR'), num: true },
                    { t: o.status || '—', num: false },
                    { t: formatTimestamp(o.executedAt || o.createdAt) || '—', num: false }
                ];
                cells.forEach(function (c) {
                    var td = document.createElement('td');
                    if (c.num) td.className = 'align-right';
                    td.textContent = c.t;
                    tr.appendChild(td);
                });
                oTbody.appendChild(tr);
            });
            oTable.appendChild(oTbody);
            oWrap.appendChild(oTable);
            card.appendChild(oWrap);
            return card;
        }

        return null;
    }

    function startProgressiveReveal(body, wrap, revealBtn, initialAutoFollow) {
        if (prefersReducedMotion() || !body || !body.children.length) {
            return;
        }

        var steps = [];
        var hiddenEls = [];
        var totalUnits = 0;
        var blocks = Array.prototype.slice.call(body.children);

        blocks.forEach(function (block) {
            if (block.classList.contains('md-table-wrap')
                || block.classList.contains('md-code-block')
                || block.classList.contains('md-hr')) {
                block.classList.add('md-reveal-hidden');
                hiddenEls.push(block);
                steps.push({ type: 'block', el: block });
                totalUnits += 35;
                return;
            }

            var textNodes = [];
            var walker = document.createTreeWalker(block, NodeFilter.SHOW_TEXT, null);
            var n;
            while ((n = walker.nextNode())) {
                if (n.nodeValue && n.nodeValue.length > 0) {
                    textNodes.push(n);
                }
            }
            if (!textNodes.length) return;

            block.classList.add('md-reveal-hidden');
            hiddenEls.push(block);

            if (block.tagName === 'UL' || block.tagName === 'OL') {
                Array.prototype.forEach.call(block.children, function (li) {
                    li.classList.add('md-reveal-hidden');
                    hiddenEls.push(li);
                });
            }

            textNodes.forEach(function (tn) {
                var full = tn.nodeValue;
                tn.nodeValue = '';
                var liParent = tn.parentElement ? tn.parentElement.closest('li') : null;
                steps.push({
                    type: 'text',
                    node: tn,
                    fullText: full,
                    shown: 0,
                    parentBlock: block,
                    groupEl: (liParent && block.contains(liParent)) ? liParent : block
                });
                totalUnits += full.length;
            });
        });

        if (!steps.length || totalUnits === 0) {
            hiddenEls.forEach(function (el) { el.classList.remove('md-reveal-hidden'); });
            return;
        }

        var targetMs;
        if (totalUnits <= 80) targetMs = Math.max(180, totalUnits * 4);
        else if (totalUnits <= 500) targetMs = 320 + (totalUnits - 80) * 1.6;
        else targetMs = Math.min(1750, 992 + (totalUnits - 500) * 0.55);

        var unitsPerMs = Math.max(0.18, totalUnits / targetMs);
        var cursorEl = document.createElement('span');
        cursorEl.className = 'chat-typing-cursor';
        cursorEl.setAttribute('aria-hidden', 'true');

        var stepIdx = 0;
        var budget = 0;
        var rafId = 0;
        var lastTime = 0;
        var finished = false;
        var autoFollow = Boolean(initialAutoFollow);

        function onScrollCheck() {
            if (!isNearBottom()) autoFollow = false;
        }

        if (messagesEl) {
            messagesEl.setAttribute('aria-live', 'off');
            messagesEl.addEventListener('scroll', onScrollCheck, { passive: true });
        }
        wrap.setAttribute('aria-busy', 'true');
        if (revealBtn) revealBtn.hidden = false;

        function cleanup() {
            if (rafId) {
                cancelAnimationFrame(rafId);
                rafId = 0;
            }
            if (cursorEl.parentNode) cursorEl.parentNode.removeChild(cursorEl);
            if (messagesEl) {
                messagesEl.removeEventListener('scroll', onScrollCheck);
                messagesEl.setAttribute('aria-live', 'polite');
            }
            wrap.setAttribute('aria-busy', 'false');
            if (revealBtn) revealBtn.hidden = true;
        }

        function finish() {
            if (finished) return;
            finished = true;
            cleanup();
            steps.forEach(function (s) {
                if (s.type === 'text') s.node.nodeValue = s.fullText;
            });
            hiddenEls.forEach(function (el) {
                el.classList.remove('md-reveal-hidden');
            });
            if (activeReveal && activeReveal.finish === finish) activeReveal = null;
            if (autoFollow) scrollToLatest(true);
            else updateScrollButton();
        }

        function cancel() {
            if (finished) return;
            finished = true;
            cleanup();
            if (activeReveal && activeReveal.cancel === cancel) activeReveal = null;
        }

        activeReveal = { finish: finish, cancel: cancel };

        function placeCursorAfterText(node) {
            var parent = node.parentNode;
            if (!parent) return;
            if (cursorEl.parentNode !== parent || cursorEl.previousSibling !== node) {
                if (node.nextSibling) parent.insertBefore(cursorEl, node.nextSibling);
                else parent.appendChild(cursorEl);
            }
        }

        function tick(now) {
            if (finished) return;
            if (!lastTime) lastTime = now;
            var dt = Math.min(50, Math.max(0, now - lastTime));
            lastTime = now;
            budget += Math.max(1, dt * unitsPerMs);

            while (stepIdx < steps.length && budget >= 1) {
                var s = steps[stepIdx];
                if (s.type === 'block') {
                    if (budget < 12 && stepIdx > 0) break;
                    s.el.classList.remove('md-reveal-hidden');
                    s.el.classList.add('md-reveal-shown');
                    if (s.el.nextSibling) body.insertBefore(cursorEl, s.el.nextSibling);
                    else body.appendChild(cursorEl);
                    budget = Math.max(0, budget - 35);
                    stepIdx++;
                } else {
                    if (s.parentBlock.classList.contains('md-reveal-hidden')) {
                        s.parentBlock.classList.remove('md-reveal-hidden');
                    }
                    if (s.groupEl && s.groupEl.classList.contains('md-reveal-hidden')) {
                        s.groupEl.classList.remove('md-reveal-hidden');
                    }
                    var remaining = s.fullText.length - s.shown;
                    var take = Math.min(remaining, Math.floor(budget));
                    if (take <= 0) break;
                    s.shown += take;
                    budget -= take;
                    s.node.nodeValue = s.fullText.slice(0, s.shown);
                    placeCursorAfterText(s.node);
                    if (s.shown >= s.fullText.length) {
                        stepIdx++;
                    }
                }
            }

            if (autoFollow) scrollToLatest(true);
            else updateScrollButton();

            if (stepIdx >= steps.length) {
                finish();
                return;
            }
            rafId = requestAnimationFrame(tick);
        }

        rafId = requestAnimationFrame(tick);
    }

    function appendBubble(role, text, toolsUsed, structuredData, structuredDataTruncated) {
        stopActiveReveal(true);
        var shouldScroll = role === 'user' || isNearBottom();
        if (!hasMessages) {
            hasMessages = true;
            updateThreadView();
        }

        var wrap = document.createElement('div');
        wrap.className = 'chat-bubble chat-bubble-' + (role === 'user' ? 'user' : 'assistant');
        var revealBtn = null;

        if (role === 'user') {
            var userLabel = document.createElement('span');
            userLabel.className = 'chat-role';
            userLabel.textContent = 'You';
            wrap.appendChild(userLabel);
        } else {
            var head = document.createElement('div');
            head.className = 'chat-bubble-head';

            var idWrap = document.createElement('div');
            idWrap.className = 'chat-assistant-id';

            var avatar = document.createElement('span');
            avatar.className = 'chat-mini-avatar';
            avatar.setAttribute('aria-hidden', 'true');
            var svgNS = 'http://www.w3.org/2000/svg';
            var svg = document.createElementNS(svgNS, 'svg');
            svg.setAttribute('viewBox', '0 0 26 26');
            svg.setAttribute('class', 'brand-mark');
            var p = document.createElementNS(svgNS, 'path');
            p.setAttribute('class', 'wick');
            p.setAttribute('d', 'M8 3v20M18 6v14');
            p.setAttribute('stroke-width', '2');
            p.setAttribute('stroke-linecap', 'round');
            var r1 = document.createElementNS(svgNS, 'rect');
            r1.setAttribute('class', 'body-up');
            r1.setAttribute('x', '4.5');
            r1.setAttribute('y', '8');
            r1.setAttribute('width', '7');
            r1.setAttribute('height', '10');
            r1.setAttribute('rx', '1.5');
            var r2 = document.createElementNS(svgNS, 'rect');
            r2.setAttribute('class', 'body-hi');
            r2.setAttribute('x', '14.5');
            r2.setAttribute('y', '9');
            r2.setAttribute('width', '7');
            r2.setAttribute('height', '7');
            r2.setAttribute('rx', '1.5');
            svg.appendChild(p);
            svg.appendChild(r1);
            svg.appendChild(r2);
            avatar.appendChild(svg);

            var roleSpan = document.createElement('span');
            roleSpan.className = 'chat-role';
            roleSpan.textContent = 'AI Assistant';

            idWrap.appendChild(avatar);
            idWrap.appendChild(roleSpan);

            var actionsWrap = document.createElement('div');
            actionsWrap.className = 'chat-bubble-actions';

            revealBtn = document.createElement('button');
            revealBtn.type = 'button';
            revealBtn.className = 'chat-reveal-btn';
            revealBtn.textContent = 'Show full';
            revealBtn.setAttribute('aria-label', 'Show complete response immediately');
            revealBtn.hidden = true;
            revealBtn.addEventListener('click', function () {
                if (activeReveal) activeReveal.finish();
            });

            var copyBtn = document.createElement('button');
            copyBtn.type = 'button';
            copyBtn.className = 'chat-copy-btn';
            copyBtn.textContent = 'Copy';
            copyBtn.setAttribute('aria-label', 'Copy assistant response');
            copyBtn.addEventListener('click', function () {
                copyResponseText(copyBtn, String(text || ''));
            });

            actionsWrap.appendChild(revealBtn);
            actionsWrap.appendChild(copyBtn);

            head.appendChild(idWrap);
            head.appendChild(actionsWrap);
            wrap.appendChild(head);
        }

        var body = document.createElement('div');
        body.className = 'chat-text';
        if (role === 'user') {
            var pUser = document.createElement('p');
            pUser.textContent = text;
            body.appendChild(pUser);
        } else {
            if (Array.isArray(structuredData) && structuredData.length > 0) {
                var cardsStack = document.createElement('div');
                cardsStack.className = 'fin-cards-stack';
                structuredData.forEach(function (item, idx) {
                    var cardEl = renderStructuredCard(item);
                    if (cardEl) {
                        cardEl.style.setProperty('--fin-stagger', Math.min(idx * 55, 275) + 'ms');
                        cardsStack.appendChild(cardEl);
                    }
                });
                if (cardsStack.childNodes.length > 0) {
                    wrap.appendChild(cardsStack);
                    if (structuredDataTruncated) {
                        var truncNotice = document.createElement('p');
                        truncNotice.className = 'fin-card-note';
                        truncNotice.textContent = 'Additional structured financial cards were omitted due to response size limits.';
                        wrap.appendChild(truncNotice);
                    }
                    var commentaryLabel = document.createElement('p');
                    commentaryLabel.className = 'fin-commentary-label';
                    commentaryLabel.textContent = 'AI Commentary · Educational only';
                    wrap.appendChild(commentaryLabel);
                }
            } else if (structuredDataTruncated) {
                var omittedOnly = document.createElement('p');
                omittedOnly.className = 'fin-card-note';
                omittedOnly.textContent = 'Structured financial cards were omitted due to response size limits.';
                wrap.appendChild(omittedOnly);
            }
            appendFormattedText(body, text);
        }
        wrap.appendChild(body);

        if (role !== 'user' && Array.isArray(toolsUsed) && toolsUsed.length > 0) {
            var uniqueTools = [];
            toolsUsed.forEach(function (t) {
                var key = String(t);
                if (uniqueTools.indexOf(key) === -1) uniqueTools.push(key);
            });
            var meta = document.createElement('div');
            meta.className = 'chat-meta';
            var prefix = document.createElement('span');
            prefix.className = 'chat-meta-label';
            prefix.textContent = 'Checked:';
            meta.appendChild(prefix);
            uniqueTools.forEach(function (toolId) {
                var chip = document.createElement('span');
                chip.className = 'chat-tool-chip';
                chip.dataset.tool = toolId;
                chip.title = 'Tool: ' + toolId;
                var friendly = TOOL_LABELS[toolId] || toolId;
                chip.appendChild(document.createTextNode(friendly));
                if (TOOL_LABELS[toolId]) {
                    var raw = document.createElement('span');
                    raw.className = 'chat-tool-raw';
                    raw.textContent = '(' + toolId + ')';
                    chip.appendChild(raw);
                }
                meta.appendChild(chip);
            });
            wrap.appendChild(meta);
        }

        messagesEl.appendChild(wrap);
        if (role !== 'user') {
            startProgressiveReveal(body, wrap, revealBtn, shouldScroll);
        }
        scrollToLatest(shouldScroll);
    }

    function resetConversation(focusInput) {
        stopActiveReveal(false);
        conversationGeneration++;
        conversationId = null;
        hasMessages = false;
        clearError();
        while (messagesEl.firstChild) {
            messagesEl.removeChild(messagesEl.firstChild);
        }
        updateThreadView();
        if (welcomeEl && !prefersReducedMotion()) {
            welcomeEl.classList.remove('is-entering');
            void welcomeEl.offsetWidth;
            welcomeEl.classList.add('is-entering');
        }
        autoResizeInput();
        if (focusInput) inputEl.focus();
    }

    function mapErrorMessage(resStatus, body) {
        if (resStatus === 401) return 'Your session expired. Please sign in again.';
        if (resStatus === 429 || (body && body.error === 'LLM_RATE_LIMIT_ERROR')) {
            return (body && body.message) || 'The AI assistant is experiencing high demand. Please wait a few seconds and try again.';
        }
        if (resStatus === 503 || (body && body.error === 'ASSISTANT_DISABLED')) {
            return (body && body.message) || 'The AI Trading Assistant is currently disabled.';
        }
        if (body && body.error === 'EMPTY_RESPONSE') {
            return 'The assistant returned an empty response. Please try rephrasing your question.';
        }
        return (body && (body.message || body.error)) || 'The AI assistant could not answer right now. Please try again.';
    }

    function sendMessage(rawText) {
        var text = (rawText || '').trim();
        if (!text || busy) return;
        if (text.length > MAX_CHARS) {
            showError('Message must be ' + MAX_CHARS + ' characters or fewer.');
            return;
        }

        clearError();
        appendBubble('user', text);
        inputEl.value = '';
        autoResizeInput();
        setBusy(true);

        var payload = { message: text };
        if (conversationId) {
            payload.conversationId = conversationId;
        }

        var requestGeneration = conversationGeneration;
        var controller = new AbortController();
        var timeout = setTimeout(function () { controller.abort(); }, 60000);
        fetch('/api/assistant/chat', {
            signal: controller.signal,
            method: 'POST',
            credentials: 'same-origin',
            headers: {
                'Content-Type': 'application/json',
                'X-XSRF-TOKEN': csrf()
            },
            body: JSON.stringify(payload)
        }).then(function (res) {
            return res.text().then(function (t) {
                var body = null;
                try { body = t ? JSON.parse(t) : null; } catch (e) { /* non-JSON */ }
                return { ok: res.ok, status: res.status, body: body };
            });
        }).then(function (r) {
            if (requestGeneration !== conversationGeneration) return;
            if (!r.ok || !r.body || !r.body.success) {
                showError(mapErrorMessage(r.status, r.body));
                return;
            }
            if (r.body.conversationId) {
                conversationId = r.body.conversationId;
            }
            appendBubble('assistant', r.body.message || '', r.body.toolsUsed, r.body.structuredData, Boolean(r.body.structuredDataTruncated));
        }).catch(function (err) {
            if (requestGeneration !== conversationGeneration) return;
            if (err && err.name === 'AbortError') {
                showError('The AI request timed out after 60 seconds. Please try again.');
            } else {
                showError('Could not reach the StockSim server. Please try again.');
            }
        }).finally(function () {
            clearTimeout(timeout);
            setBusy(false);
            inputEl.focus();
        });
    }

    formEl.addEventListener('submit', function (e) {
        e.preventDefault();
        sendMessage(inputEl.value);
    });

    inputEl.addEventListener('compositionstart', function () { isComposing = true; });
    inputEl.addEventListener('compositionend', function () { isComposing = false; });

    inputEl.addEventListener('keydown', function (e) {
        if (e.key === 'Enter' && !e.shiftKey && !isComposing && !e.isComposing) {
            e.preventDefault();
            sendMessage(inputEl.value);
        }
    });

    inputEl.addEventListener('input', autoResizeInput);

    if (messagesEl) {
        messagesEl.addEventListener('scroll', updateScrollButton, { passive: true });
    }

    if (scrollBtn) {
        scrollBtn.addEventListener('click', function () {
            scrollToLatest(true);
        });
    }

    if (capToggleBtn && capPanelEl) {
        capToggleBtn.addEventListener('click', function () {
            var nextHidden = !capPanelEl.hidden;
            capPanelEl.hidden = nextHidden;
            capToggleBtn.setAttribute('aria-expanded', String(!nextHidden));
        });
    }

    newBtn.addEventListener('click', function () {
        if (!busy) resetConversation(true);
    });

    starterBtns.forEach(function (btn) {
        btn.addEventListener('click', function () {
            sendMessage(btn.getAttribute('data-assistant-prompt'));
        });
    });

    resetConversation(false);
});

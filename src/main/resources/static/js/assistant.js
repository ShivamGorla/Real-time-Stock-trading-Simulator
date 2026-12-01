/* Read-only AI Trading Assistant chat experience on assistant.html.
   Endpoints: POST /api/assistant/chat (CSRF protected).
   Security: Strictly DOM-node creation via textContent / createTextNode — NEVER uses innerHTML
   or HTML parsing, preventing XSS from untrusted LLM output while safely formatting bold, code, and bullets. */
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

    var conversationId = null;
    var busy = false;
    var hasMessages = false;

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
    }

    /**
     * Safely formats inline **bold** and `code` spans using DOM text nodes only.
     * Any raw HTML tags (e.g. <img ...>, <script>) remain literal text nodes.
     */
    function appendInlineNodes(target, line) {
        var pattern = /(\*\*[^*\n]+\*\*|`[^`\n]+`)/g;
        var lastIndex = 0;
        var match;
        while ((match = pattern.exec(line)) !== null) {
            if (match.index > lastIndex) {
                target.appendChild(document.createTextNode(line.slice(lastIndex, match.index)));
            }
            var token = match[0];
            if (token.startsWith('**') && token.endsWith('**')) {
                var strong = document.createElement('strong');
                strong.textContent = token.slice(2, -2);
                target.appendChild(strong);
            } else if (token.startsWith('`') && token.endsWith('`')) {
                var code = document.createElement('code');
                code.textContent = token.slice(1, -1);
                target.appendChild(code);
            }
            lastIndex = pattern.lastIndex;
        }
        if (lastIndex < line.length) {
            target.appendChild(document.createTextNode(line.slice(lastIndex)));
        }
    }

    /**
     * Renders plain text with safe paragraph, bullet list, **bold**, and `code` formatting
     * strictly via DOM APIs (never innerHTML).
     */
    function appendFormattedText(container, text) {
        var lines = String(text || '').replace(/\r\n/g, '\n').split('\n');
        var listEl = null;
        var paragraphLines = [];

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
        }

        lines.forEach(function (line) {
            var trimmed = line.trim();
            if (!trimmed) {
                flushParagraph();
                flushList();
                return;
            }
            var bulletMatch = trimmed.match(/^[-*•]\s+(.*)$/);
            if (bulletMatch) {
                flushParagraph();
                if (!listEl) listEl = document.createElement('ul');
                var li = document.createElement('li');
                appendInlineNodes(li, bulletMatch[1]);
                listEl.appendChild(li);
            } else {
                flushList();
                paragraphLines.push(line);
            }
        });

        flushParagraph();
        flushList();
    }

    function appendBubble(role, text, toolsUsed) {
        if (!hasMessages) {
            hasMessages = true;
            updateThreadView();
        }

        var wrap = document.createElement('div');
        wrap.className = 'chat-bubble chat-bubble-' + (role === 'user' ? 'user' : 'assistant');

        var label = document.createElement('span');
        label.className = 'chat-role';
        label.textContent = role === 'user' ? 'You' : 'AI Assistant';
        wrap.appendChild(label);

        var body = document.createElement('div');
        body.className = 'chat-text';
        if (role === 'user') {
            var p = document.createElement('p');
            p.textContent = text;
            body.appendChild(p);
        } else {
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
        messagesEl.scrollTop = messagesEl.scrollHeight;
    }

    function resetConversation(focusInput) {
        conversationId = null;
        hasMessages = false;
        clearError();
        while (messagesEl.firstChild) {
            messagesEl.removeChild(messagesEl.firstChild);
        }
        updateThreadView();
        if (focusInput) inputEl.focus();
    }

    function sendMessage(rawText) {
        var text = (rawText || '').trim();
        if (!text || busy) return;
        if (text.length > 4000) {
            showError('Message must be 4000 characters or fewer.');
            return;
        }

        clearError();
        appendBubble('user', text);
        inputEl.value = '';
        setBusy(true);

        var payload = { message: text };
        if (conversationId) {
            payload.conversationId = conversationId;
        }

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
            if (r.status === 401) {
                showError('Your session expired. Please sign in again.');
                return;
            }
            if (r.status === 503 || (r.body && r.body.error === 'ASSISTANT_DISABLED')) {
                showError((r.body && r.body.message) || 'The AI Trading Assistant is currently disabled.');
                return;
            }
            if (!r.ok || !r.body || !r.body.success) {
                var errMsg = (r.body && (r.body.message || r.body.error)) || 'The AI assistant could not answer right now. Please try again.';
                showError(errMsg);
                return;
            }
            if (r.body.conversationId) {
                conversationId = r.body.conversationId;
            }
            appendBubble('assistant', r.body.message || '', r.body.toolsUsed);
        }).catch(function () {
            showError('Could not reach the StockSim server. Please try again.');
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

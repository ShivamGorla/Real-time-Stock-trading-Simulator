/* Durable Playwright QA suite for the AI Assistant UI, Markdown renderer, clipboard feedback, and structured cards. */
const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const path = require('node:path');
const http = require('node:http');
const os = require('node:os');

const modules = process.env.QA_NODE_MODULES || path.join(os.tmpdir(), 'stocksim-qa-tools/node_modules');
const { chromium } = require(path.join(modules, 'playwright'));
const { default: AxeBuilder } = require(path.join(modules, '@axe-core/playwright'));

const root = path.resolve(__dirname, '..');
const shotDir = path.join(__dirname, 'screenshots');

async function main() {
    await fs.mkdir(shotDir, { recursive: true });
    const server = http.createServer(async (req, res) => {
        try {
            const pathname = new URL(req.url, 'http://localhost').pathname;
            const target = pathname === '/' ? '/index.html' : pathname;
            const file = path.resolve(root, 'src/main/resources/static', '.' + target);
            assert(file.startsWith(path.join(root, 'src/main/resources/static') + path.sep));
            res.setHeader('Content-Type', file.endsWith('.js') ? 'text/javascript' : file.endsWith('.css') ? 'text/css' : file.endsWith('.svg') ? 'image/svg+xml' : 'text/html');
            res.end(await fs.readFile(file));
        } catch { res.statusCode = 404; res.end(); }
    });
    await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
    server.unref();
    const baseURL = `http://127.0.0.1:${server.address().port}`;

    const engine = process.argv.includes('--opera') ? 'opera' : 'edge';
    const executablePath = process.env.QA_BROWSER || (engine === 'opera'
        ? path.join(os.homedir(), 'AppData/Local/Programs/Opera GX/opera.exe')
        : 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe');

    const browser = await chromium.launch({ executablePath, headless: true });
    const context = await browser.newContext({ viewport: { width: 1440, height: 900 } });
    const page = await context.newPage();
    const pageErrors = [];
    page.on('pageerror', e => pageErrors.push(e.message));

    let mode = 'cards_and_mismatch';
    await page.route('https://**', route => route.abort());
    await page.route('**/api/**', async route => {
        const pathname = new URL(route.request().url()).pathname;
        if (pathname === '/api/user/me') {
            return route.fulfill({ json: { id: 1, publicUserId: 100001, username: 'qa_ui', name: 'QA Designer', email: 'qa@example.invalid', virtualBalance: 100000 } });
        }
        if (pathname === '/api/health') return route.fulfill({ json: { status: 'UP' } });
        if (pathname === '/api/assistant/chat') {
            if (mode === 'rate_limit') return route.fulfill({ status: 429, json: { error: 'LLM_RATE_LIMIT_ERROR', message: 'Rate limit reached.' } });
            if (mode === 'unauth') return route.fulfill({ status: 401, json: { error: 'Unauthorized' } });
            if (mode === 'disabled') return route.fulfill({ status: 503, json: { error: 'ASSISTANT_DISABLED', message: 'Disabled.' } });
            if (mode === 'empty') return route.fulfill({ json: { success: false, error: 'EMPTY_RESPONSE', message: 'Empty.' } });
            if (mode === 'empty_orders_and_truncated') {
                return route.fulfill({
                    json: {
                        success: true,
                        conversationId: 'conv-empty-orders',
                        toolsUsed: ['get_order_history'],
                        structuredData: [
                            { tool: 'get_order_history', kind: 'ORDER_HISTORY', capturedAt: '2026-12-11T10:00:00Z', data: { orders: [], page: 0, size: 20, totalElements: 0, totalPages: 0 } }
                        ],
                        structuredDataTruncated: true,
                        message: 'No matching orders in that page.'
                    }
                });
            }
            if (mode === 'long_tables') {
                const holdings = Array.from({ length: 20 }, (_, i) => ({
                    symbol: 'SYM' + (i + 1), companyName: 'Company ' + (i + 1), quantity: i + 1,
                    averageCost: '100.00', currentPrice: '105.00', currentMarketValue: String((i + 1) * 105) + '.00',
                    unrealizedPnl: String((i + 1) * 5) + '.00'
                }));
                const orders = Array.from({ length: 20 }, (_, i) => ({
                    id: 100 - i, symbol: 'SYM' + (i + 1), side: i % 2 === 0 ? 'BUY' : 'SELL',
                    quantity: 2, executionPrice: '105.00', status: 'EXECUTED', currency: 'INR',
                    executedAt: '2026-12-11T10:00:00Z'
                }));
                return route.fulfill({
                    json: {
                        success: true,
                        conversationId: 'conv-long',
                        toolsUsed: ['get_holdings', 'get_order_history'],
                        structuredData: [
                            { tool: 'get_holdings', kind: 'HOLDINGS', capturedAt: '2026-12-11T10:00:00Z', truncated: true, totalCount: 25, data: { holdings } },
                            { tool: 'get_order_history', kind: 'ORDER_HISTORY', capturedAt: '2026-12-11T10:00:00Z', truncated: true, totalCount: 30, data: { orders, page: 0, size: 20, totalElements: 30, totalPages: 2 } }
                        ],
                        message: 'Showing capped holdings and order history.'
                    }
                });
            }
            return route.fulfill({
                json: {
                    success: true,
                    conversationId: 'conv-cards',
                    toolsUsed: ['get_wallet_balance', 'get_portfolio', 'get_stock_information', 'preview_trade_proposal'],
                    structuredData: [
                        { tool: 'get_wallet_balance', kind: 'WALLET_BALANCE', capturedAt: '2026-12-11T10:00:00Z', data: { balance: '98264.88', currency: 'INR' } },
                        { tool: 'get_portfolio', kind: 'PORTFOLIO_SUMMARY', capturedAt: '2026-12-11T10:00:00Z', data: { walletBalance: '98264.88', currency: 'INR', totalInvestedValue: '1735.12', totalCurrentMarketValue: '1726.53', totalUnrealizedPnl: '-8.59', totalRealizedPnl: '0.00', totalAccountEquity: '99991.41', generatedAt: '2026-12-11T10:00:00Z' } },
                        { tool: 'get_stock_information', kind: 'STOCK_INFORMATION', capturedAt: '2026-12-11T10:00:00Z', data: { symbol: 'INFY', companyName: 'Infosys Ltd', currentPrice: '1899.77', change: '-8.59', changePercent: '-0.45', currency: 'INR', simulated: true, lastUpdated: '2026-12-11T10:00:00Z' } },
                        { tool: 'preview_trade_proposal', kind: 'TRADE_PREVIEW', capturedAt: '2026-12-11T10:00:00Z', data: { symbol: 'INFY', companyName: 'Infosys Ltd', side: 'BUY', quantity: 2, estimatedPrice: '1899.77', estimatedTotalAmount: '3799.54', currency: 'INR', currentWalletBalance: '98264.88', currentHoldingQuantity: 1, executable: true, estimatedBalanceAfter: '94465.34', validationMessage: 'Sufficient virtual funds available.', advisoryNotice: 'Non-binding preview only.', generatedAt: '2026-12-11T10:00:00Z' } }
                    ],
                    message: [
                        '__Bold__ and ***bold italic*** and *italic* prose.',
                        'Deliberately wrong model prose: estimated total is ₹99,999.00.',
                        '',
                        '| Metric | Pipe \\| Escaped | Delta |',
                        '| :--- | :---: | --- |',
                        '| Unrealized P&L | INFY | -₹8.59 (-0.50%) |',
                        '',
                        'XSS: `<img src=x onerror=window.__xss=1>` <script>window.__xss=2</script>'
                    ].join('\n')
                }
            });
        }
        return route.fulfill({ json: {} });
    });

    await page.goto(baseURL + '/assistant.html');
    await page.waitForFunction(() => document.getElementById('assistant-welcome') && !document.getElementById('assistant-welcome').hidden);
    await page.screenshot({ path: path.join(shotDir, 'assistant-welcome-light-1440.png') });

    // Submit Shift+Enter + Enter
    const ta = page.locator('#assistant-input');
    await ta.focus();
    await ta.type('Check cards');
    await page.keyboard.press('Shift+Enter');
    await ta.type('and preview');
    await page.keyboard.press('Enter');

    await page.waitForFunction(() => document.querySelectorAll('.chat-bubble-assistant').length === 1);
    assert.equal(await page.evaluate(() => window.__xss || 0), 0);
    assert.equal(await page.locator('.chat-bubble-assistant script').count(), 0);
    assert.equal(await page.locator('.chat-bubble-assistant img').count(), 0);

    // Structured cards verified
    assert.equal(await page.locator('.fin-card[data-kind="WALLET_BALANCE"]').count(), 1);
    assert.equal(await page.locator('.fin-card[data-kind="PORTFOLIO_SUMMARY"]').count(), 1);
    assert.equal(await page.locator('.fin-card[data-kind="STOCK_INFORMATION"]').count(), 1);
    const previewCard = page.locator('.fin-card[data-kind="TRADE_PREVIEW"]');
    assert.equal(await previewCard.count(), 1);
    assert((await previewCard.textContent()).includes('3,799.54'));
    assert(!(await previewCard.textContent()).includes('99,999.00'));
    assert((await previewCard.textContent()).includes('Preview only'));
    assert((await page.locator('.fin-commentary-label').textContent()).includes('AI Commentary'));
    assert((await page.locator('.chat-bubble-assistant .chat-text').first().textContent()).includes('99,999.00'));

    // Nested Markdown + -₹8.59 (-0.50%) numeric alignment
    assert.equal(await page.locator('.chat-text strong').first().textContent(), 'Bold');
    assert.equal(await page.locator('.chat-text strong em').first().textContent(), 'bold italic');
    assert.equal(await page.locator('.md-table td.is-num').count(), 1);

    // Clipboard failure -> must NOT say Copied, must say Copy failed + announce via aria-live
    await page.evaluate(() => {
        Object.defineProperty(navigator, 'clipboard', {
            configurable: true,
            value: { writeText: () => Promise.reject(new Error('Denied')) }
        });
        document.execCommand = () => false;
    });
    await page.locator('.chat-copy-btn').first().click();
    await page.waitForFunction(() => document.querySelector('.chat-copy-btn').textContent === 'Copy failed');
    assert((await page.locator('#assistant-copy-status').textContent()).includes('Could not copy'));

    // Clipboard success -> says Copied + aria-live announcement
    await page.evaluate(() => {
        Object.defineProperty(navigator, 'clipboard', {
            configurable: true,
            value: { writeText: () => Promise.resolve() }
        });
    });
    await page.locator('.chat-copy-btn').first().click();
    await page.waitForFunction(() => document.querySelector('.chat-copy-btn').textContent === 'Copied');
    assert((await page.locator('#assistant-copy-status').textContent()).includes('copied'));

    await page.screenshot({ path: path.join(shotDir, 'assistant-cards-light-1440.png') });

    const axe = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa']).analyze();
    assert.equal(axe.violations.length, 0, 'Axe violations: ' + JSON.stringify(axe.violations));

    // Long holdings & order history tables
    mode = 'long_tables';
    await page.locator('#assistant-input').fill('Show long tables');
    await page.keyboard.press('Enter');
    await page.waitForFunction(() => document.querySelectorAll('.chat-bubble-assistant').length === 2);
    assert.equal(await page.locator('.fin-card[data-kind="HOLDINGS"] tbody tr').count(), 20);
    assert.equal(await page.locator('.fin-card[data-kind="HOLDINGS"] .fin-card-title').textContent(), 'Holdings');
    assert.equal(await page.locator('.fin-card[data-kind="ORDER_HISTORY"] tbody tr').count(), 20);
    await page.screenshot({ path: path.join(shotDir, 'assistant-tables-light-1440.png') });

    // Empty filtered/paginated order history + structuredDataTruncated notice
    mode = 'empty_orders_and_truncated';
    await page.locator('#assistant-input').fill('Check empty page');
    await page.keyboard.press('Enter');
    await page.waitForFunction(() => document.querySelectorAll('.chat-bubble-assistant').length === 3);
    assert((await page.locator('.chat-bubble-assistant').nth(2).textContent()).includes('No orders found for this selection.'));
    assert((await page.locator('.chat-bubble-assistant').nth(2).textContent()).includes('omitted due to response size limits'));

    // Dark theme + responsive widths
    await page.locator('[data-theme-toggle]').click();
    await page.screenshot({ path: path.join(shotDir, 'assistant-cards-dark-1440.png') });

    for (const w of [1920, 1440, 1280, 768, 390, 360]) {
        await page.setViewportSize({ width: w, height: w <= 420 ? 844 : 900 });
        const ov = await page.evaluate(() => document.documentElement.scrollWidth > document.documentElement.clientWidth);
        assert.equal(ov, false, 'Horizontal overflow at ' + w + 'px');
        if (w === 390) await page.screenshot({ path: path.join(shotDir, 'assistant-dark-390.png') });
        if (w === 360) await page.screenshot({ path: path.join(shotDir, 'assistant-dark-360.png') });
    }

    // Error recovery check
    mode = 'rate_limit';
    await page.locator('#assistant-input').fill('Trigger rate limit');
    await page.keyboard.press('Enter');
    await page.locator('#assistant-error').waitFor({ state: 'visible' });

    assert.equal(pageErrors.length, 0);
    console.log(JSON.stringify({ status: 'PASS', engine, axeViolations: axe.violations.length, pageErrors }));
    await browser.close();
}

main().catch(e => { console.error(e); process.exit(1); });

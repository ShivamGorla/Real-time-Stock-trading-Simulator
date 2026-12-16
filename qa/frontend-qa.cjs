/* Browser fixtures test multi-page frontend behavior; live-qa.cjs tests the real server/MySQL. */
const assert = require('node:assert/strict');
const fs = require('node:fs/promises');
const path = require('node:path');
const http = require('node:http');
const os = require('node:os');
const modules = process.env.QA_NODE_MODULES || path.join(os.tmpdir(), 'stocksim-qa-tools/node_modules');
const { chromium, firefox } = require(path.join(modules, 'playwright'));
const { default: AxeBuilder } = require(path.join(modules, '@axe-core/playwright'));
const root = path.resolve(__dirname, '..');
const results = [];
const errors = [];
const delay = ms => new Promise(resolve => setTimeout(resolve, ms));

async function main() {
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
    const engine = process.argv.includes('--firefox') ? 'firefox' : process.argv.includes('--opera') ? 'opera' : (process.env.QA_BROWSER_ENGINE || 'edge');
    const executablePath = process.env.QA_BROWSER || (engine === 'opera' ? path.join(os.homedir(), 'AppData/Local/Programs/Opera GX/opera.exe') : 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe');
    const browser = engine === 'firefox' ? await firefox.launch({ headless: true, timeout: 15000 }) : await chromium.launch({ executablePath, headless: true, timeout: 15000 });
    const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
    const page = await context.newPage();
    await page.clock.install();
    page.on('pageerror', e => errors.push(e.message));
    const consoleErrors = [];
    page.on('console', message => { if (message.type() === 'error') consoleErrors.push(message.text()); });

    let user = { id: 900001, publicUserId: 900001, username: 'qa_fixture', name: 'QA Fixture', email: 'qa@example.invalid', virtualBalance: 100000, createdAt: '2026-11-18', emailVerified: true };
    const stock = (symbol, currentPrice) => ({ symbol, companyName: symbol === 'INFY' ? 'Infosys Limited' : 'Tata Consultancy Services', currentPrice, change: 10, changePercent: 0.67, lastUpdated: new Date().toISOString() });
    let stocks = [stock('INFY', 1500), stock('TCS', 3000)];
    let portfolio = { walletBalance: 100000, totalInvestedValue: 0, totalCurrentMarketValue: 0, totalPnl: 0, totalAccountEquity: 100000, totalRealizedPnl: 0, totalUnrealizedPnl: 0, holdings: [] };
    let orders = [], calls = [];
    let orderFailure = null, topupFailure = false, assistantFailure = false, historyDelay = false, failedLogout = false, offline = false, slowPortfolio = false, tradeUpdatesPortfolio = false, unauthenticated = false, loginStatus = 200, loginBody = null;

    await page.route('https://**', route => route.abort());
    await page.route('**/api/**', async route => {
        const request = route.request(), pathname = new URL(request.url()).pathname;
        let body = null;
        try { body = request.postDataJSON(); } catch { body = request.postData(); }
        calls.push({ pathname, method: request.method(), body, key: request.headers()['idempotency-key'] });
        if (offline) return route.abort();
        if (pathname === '/api/auth/login') {
            if (loginBody) return route.fulfill({ status: loginStatus, json: loginBody });
            return route.fulfill({ status: loginStatus, body: '' });
        }
        if (pathname === '/api/auth/verify-email') {
            if (request.method() !== 'POST') return route.fulfill({ status: 405, json: { error: 'Method Not Allowed' } });
            return route.fulfill({ status: 200, json: { message: 'Email verified. You can sign in.' } });
        }
        if (pathname === '/api/user/me') {
            if (unauthenticated) return route.fulfill({ status: 401, json: { error: 'Unauthorized' } });
            return route.fulfill({ json: user });
        }
        if (pathname === '/api/health') return route.fulfill({ json: { status: 'UP' } });
        if (pathname === '/api/stocks') return route.fulfill({ json: stocks });
        if (pathname === '/api/portfolio') {
            const snapshot = structuredClone(portfolio);
            if (slowPortfolio) await delay(400);
            return route.fulfill({ json: snapshot });
        }
        if (pathname === '/api/orders') return route.fulfill({ json: orders });
        if (pathname.endsWith('/history')) {
            const infy = pathname.includes('/INFY/');
            if (historyDelay && infy) await delay(250);
            const now = Date.now();
            return route.fulfill({
                json: [
                    { price: infy ? 1488 : 2975, recordedAt: new Date(now - 3600000).toISOString() },
                    { price: infy ? 1495 : 2990, recordedAt: new Date(now - 1800000).toISOString() },
                    { price: infy ? 1500 : 3000, recordedAt: new Date(now).toISOString() }
                ]
            }).catch(() => {});
        }
        if (pathname.startsWith('/api/orders/')) {
            await delay(100);
            if (orderFailure === 'network') return route.abort();
            if (orderFailure === '401') return route.fulfill({ status: 401, json: { error: 'Unauthorized' } });
            if (orderFailure === '403') return route.fulfill({ status: 403, json: { error: 'Invalid CSRF token' } });
            if (orderFailure === '503') return route.fulfill({ status: 503, json: { error: 'Database lock timeout. Please retry.' } });
            if (orderFailure === 'generic_422') return route.fulfill({ status: 422, json: { error: 'Unconfirmed 422 response' } });
            if (orderFailure === '422') return route.fulfill({ status: 422, json: { error: 'Insufficient funds', status: 'REJECTED', orderId: 99, clientOrderId: body.clientOrderId } });
            const order = { id: orders.length + 1, ...body, side: pathname.endsWith('buy') ? 'BUY' : 'SELL', status: 'EXECUTED', executionPrice: 1500, createdAt: new Date().toISOString() };
            orders.push(order);
            if (tradeUpdatesPortfolio) portfolio = { ...portfolio, walletBalance: 95000 };
            return route.fulfill({ status: 201, json: order });
        }
        if (pathname === '/api/payments/top-up') {
            await delay(100);
            if (topupFailure === 'abort' || topupFailure === true) return route.abort();
            if (topupFailure === 'status409') return route.fulfill({ status: 409, json: { error: 'Concurrent modification' } });
            if (topupFailure === 'status503') return route.fulfill({ status: 503, json: { error: 'Settlement unavailable' } });
            if (topupFailure === 'status401') return route.fulfill({ status: 401, json: { error: 'Session expired' } });
            if (topupFailure === 'failed') return route.fulfill({ status: 200, json: { status: 'FAILED', amount: body.amount, failureReason: 'Wallet balance limit exceeded' } });
            portfolio = { ...portfolio, walletBalance: portfolio.walletBalance + body.amount, totalAccountEquity: portfolio.totalAccountEquity + body.amount };
            user = { ...user, virtualBalance: portfolio.walletBalance };
            return route.fulfill({ json: { status: 'SUCCESS', amount: body.amount } });
        }
        if (pathname === '/api/assistant/chat') {
            if (assistantFailure) return route.fulfill({ status: 429, json: { error: 'LLM_RATE_LIMIT_ERROR', message: 'Try again shortly.' } });
            return route.fulfill({ json: { success: true, conversationId: 'fixture-conversation', message: 'Your balance is **₹1,00,000.00** <img src=x onerror=alert(1)>', toolsUsed: ['get_portfolio'] } });
        }
        if (pathname === '/api/auth/logout') return route.fulfill({ status: failedLogout ? 500 : 200, body: '' });
        return route.fulfill({ status: 500, json: { error: 'Fixture does not support this endpoint' } });
    });

    await page.addInitScript(() => {
        window.qaMetrics = { formatters: 0 };
        const Native = Intl.NumberFormat;
        Intl.NumberFormat = new Proxy(Native, { construct(target, args) { window.qaMetrics.formatters++; return Reflect.construct(target, args); } });
    });

    async function marketReady() {
        await page.waitForFunction(() => document.getElementById('market-selected-symbol')?.textContent !== 'Select a stock' && !document.getElementById('trade-order-submit')?.disabled && !document.getElementById('trading-refresh')?.disabled);
    }
    async function test(name, fn) {
        try { await fn(); results.push({ name, status: 'PASS' }); }
        catch (error) { results.push({ name, status: 'FAIL', error: error.message }); }
    }

    /* ---------- Phase 1: Homepage roadmap removal & legal nav check ---------- */
    await test('Homepage and legal pages have no roadmap section or #roadmap links', async () => {
        await page.goto(baseURL + '/index.html');
        assert.equal(await page.locator('#roadmap').count(), 0);
        assert.equal(await page.locator('a[href*="#roadmap"]').count(), 0);
        const bodyText = await page.locator('body').textContent();
        assert(!bodyText.includes("What's ready, and what's next"), 'Roadmap heading still present');
        assert(await page.locator('.hero').isVisible());
        assert(await page.locator('#how').isVisible());
        assert(await page.locator('.cta-band').isVisible());
        for (const legal of ['/privacy.html', '/terms.html']) {
            await page.goto(baseURL + legal);
            assert.equal(await page.locator('a[href*="#roadmap"]').count(), 0);
        }
    });

    /* ---------- Phase 3: Login animation & failed login ---------- */
    await test('Failed login shows error, does not activate overlay, and does not redirect', async () => {
        loginStatus = 401;
        await page.goto(baseURL + '/login.html');
        await page.locator('#username').fill('wrong_user');
        await page.locator('#password').fill('wrong_pass');
        await page.locator('#login-form button[type=submit]').click();
        await page.locator('#form-error').waitFor({ state: 'visible' });
        assert.equal(await page.locator('#login-success-overlay').evaluate(el => el.classList.contains('is-active')), false);
        assert(page.url().includes('/login.html'));
        assert.equal(await page.locator('#login-form button[type=submit]').isEnabled(), true);
        loginStatus = 200;
    });

    await test('Login 403 distinguishes EMAIL_NOT_VERIFIED vs CSRF_INVALID vs generic 403', async () => {
        loginStatus = 403;
        loginBody = { code: 'CSRF_INVALID', error: 'Your security token expired or is missing. Refresh the page and try again.' };
        await page.locator('#username').fill('u1'); await page.locator('#password').fill('p1');
        await page.locator('#login-form button[type=submit]').click();
        await page.waitForFunction(() => document.getElementById('form-error')?.textContent.includes('security token'));
        assert(!((await page.locator('#form-error').textContent()) || '').toLowerCase().includes('verify your email'));

        loginBody = { code: 'ACCESS_DENIED', error: 'Access denied.' };
        await page.locator('#username').fill('u1'); await page.locator('#password').fill('p1');
        await page.locator('#login-form button[type=submit]').click();
        await page.waitForFunction(() => document.getElementById('form-error')?.textContent.includes('Access denied'));

        loginBody = { code: 'EMAIL_NOT_VERIFIED', error: 'Please verify your email first.' };
        await page.locator('#username').fill('u1'); await page.locator('#password').fill('p1');
        await page.locator('#login-form button[type=submit]').click();
        await page.waitForFunction(() => document.getElementById('form-error')?.textContent.includes('verify your email'));
        loginStatus = 200;
        loginBody = null;
    });

    await test('verify-email.html GET does not auto-submit; explicit button click sends POST', async () => {
        const beforeVerifyCalls = calls.filter(c => c.pathname === '/api/auth/verify-email').length;
        await page.goto(baseURL + '/verify-email.html?token=tok123');
        await page.waitForSelector('#confirm-verify-btn');
        assert.equal(calls.filter(c => c.pathname === '/api/auth/verify-email').length, beforeVerifyCalls);
        await page.locator('#confirm-verify-btn').click();
        await page.waitForFunction(() => document.getElementById('result')?.textContent.includes('Email verified'));
        const afterCalls = calls.filter(c => c.pathname === '/api/auth/verify-email');
        assert.equal(afterCalls.length, beforeVerifyCalls + 1);
        assert.equal(afterCalls.at(-1).method, 'POST');
        await page.goto(baseURL + '/login.html');
    });

    await test('Successful login displays branded transition overlay and redirects to dashboard', async () => {
        await page.emulateMedia({ reducedMotion: 'no-preference' });
        await page.locator('#username').fill('qa_fixture');
        await page.locator('#password').fill('ValidPass123!');
        await page.locator('#login-form button[type=submit]').click();
        await page.waitForFunction(() => document.getElementById('login-success-overlay')?.classList.contains('is-active'));
        await page.clock.fastForward(600);
        await page.waitForURL('**/dashboard.html');
    });

    await test('Successful login skips transition animation when prefers-reduced-motion is enabled', async () => {
        await page.emulateMedia({ reducedMotion: 'reduce' });
        await page.goto(baseURL + '/login.html');
        await page.locator('#username').fill('qa_fixture');
        await page.locator('#password').fill('ValidPass123!');
        await page.locator('#login-form button[type=submit]').click();
        await page.waitForURL('**/dashboard.html');
        await page.emulateMedia({ reducedMotion: 'no-preference' });
    });

    await test('Unauthenticated direct navigation to protected page redirects to login', async () => {
        unauthenticated = true;
        await page.goto(baseURL + '/market.html');
        await page.waitForURL('**/login.html');
        unauthenticated = false;
    });

    /* ---------- Dashboard ---------- */
    calls.length = 0;
    await page.goto(baseURL + '/dashboard.html');
    await page.waitForFunction(() => document.getElementById('user-name')?.textContent === 'QA Fixture' && document.getElementById('dash-equity')?.textContent.includes('1,00,000'));

    await test('Dashboard: single profile fetch, genuine empty holdings, quick nav links, no focus theft', async () => {
        assert.equal(calls.filter(c => c.pathname === '/api/user/me').length, 1);
        assert(await page.locator('#dash-holdings-empty').isVisible());
        assert(await page.locator('#dash-orders-empty').isVisible());
        for (const href of ['/market.html', '/portfolio.html', '/assistant.html', '/account.html']) {
            assert(await page.locator(`nav a[href="${href}"]`).count() === 1);
        }
        assert.equal(await page.locator('nav a[href="/dashboard.html"]').getAttribute('aria-current'), 'page');
    });

    await test('Dashboard: failed logout stays on page and reports error via page-alert', async () => {
        failedLogout = true;
        await page.locator('#logout-btn').click();
        await page.waitForFunction(() => document.getElementById('page-alert')?.textContent.includes('Sign out failed'));
        assert(page.url().includes('/dashboard.html'));
        failedLogout = false;
    });

    /* ---------- Market ---------- */
    await page.goto(baseURL + '/market.html');
    await marketReady();
    const initial = await page.evaluate(() => window.qaMetrics);

    await test('Market: five refreshes finish without formatter recreation', async () => {
        for (let i = 0; i < 5; i++) { await page.locator('#trading-refresh').click(); await marketReady(); }
        assert.equal((await page.evaluate(() => window.qaMetrics)).formatters, initial.formatters);
    });
    const afterFiveRefreshes = await page.evaluate(() => window.qaMetrics);

    await test('Market: BUY cancellation sends nothing; confirmation sends one UUID and no client price', async () => {
        page.once('dialog', dialog => dialog.dismiss()); await page.locator('#trade-order-submit').click();
        assert.equal(calls.filter(c => c.pathname === '/api/orders/buy').length, 0);
        page.once('dialog', dialog => dialog.accept());
        await page.locator('#trade-order-form').evaluate(form => { form.dispatchEvent(new Event('submit', { cancelable: true })); form.dispatchEvent(new Event('submit', { cancelable: true })); });
        await page.waitForFunction(() => document.getElementById('trade-order-feedback').textContent.includes('EXECUTED'));
        const posts = calls.filter(c => c.pathname === '/api/orders/buy'); assert.equal(posts.length, 1);
        assert.match(posts[0].body.clientOrderId, /^[\da-f]{8}-[\da-f]{4}-4[\da-f]{3}-[89ab][\da-f]{3}-[\da-f]{12}$/i);
        assert.deepEqual(Object.keys(posts[0].body).sort(), ['clientOrderId', 'quantity', 'symbol']);
    });

    await test('Market: 422 rejection clears pending UUID and hides retry button', async () => {
        await marketReady(); orderFailure = '422'; page.once('dialog', dialog => dialog.accept()); await page.locator('#trade-order-submit').click();
        await page.waitForFunction(() => document.getElementById('trade-order-feedback')?.textContent.includes('Insufficient'));
        assert.equal(await page.locator('#trade-order-reconcile').isVisible(), false);
        assert.equal(await page.evaluate(() => sessionStorage.getItem('stocksim.pendingOrder.900001')), null);
        await page.reload(); await marketReady();
        assert.equal(await page.locator('#trade-order-reconcile').isVisible(), false);
        // Generic 422 without confirmed REJECTED status, 503, and 401/403 during recovery retain clientOrderId
        for (const errMode of ['generic_422', '503']) {
            orderFailure = errMode; page.once('dialog', dialog => dialog.accept()); await page.locator('#trade-order-submit').click();
            await page.locator('#trade-order-reconcile').waitFor({ state: 'visible' });
            const p = await page.evaluate(() => JSON.parse(sessionStorage.getItem('stocksim.pendingOrder.900001')));
            assert(p && p.id);
            if (errMode === '503') {
                for (const authErr of ['401', '403']) {
                    orderFailure = authErr;
                    page.once('dialog', dialog => dialog.accept());
                    await page.locator('#trade-order-submit').click();
                    await page.waitForFunction(() => !document.getElementById('trade-order-submit').disabled);
                    const stillPending = await page.evaluate(() => JSON.parse(sessionStorage.getItem('stocksim.pendingOrder.900001')));
                    assert.equal(stillPending?.id, p.id, 'Auth/CSRF failure during recovery must not discard clientOrderId');
                }
            }
            const buyPostsBeforeReconcile = calls.filter(c => c.pathname === '/api/orders/buy').length;
            orders.push({ id: orders.length + 1, clientOrderId: p.id, side: 'BUY', symbol: 'INFY', quantity: 1, status: 'EXECUTED', executionPrice: 1500, createdAt: new Date().toISOString() });
            await page.locator('#trade-order-reconcile').click();
            await page.locator('#trade-order-reconcile').waitFor({ state: 'hidden' });
            assert.equal(calls.filter(c => c.pathname === '/api/orders/buy').length, buyPostsBeforeReconcile);
        }
        orderFailure = null;
    });

    await test('Market: ambiguous network failure reuses UUID; changed order cannot discard it', async () => {
        orderFailure = 'network'; page.once('dialog', dialog => dialog.accept()); await page.locator('#trade-order-submit').click();
        await page.locator('#trade-order-reconcile').waitFor({ state: 'visible' });
        const original = calls.filter(c => c.pathname === '/api/orders/buy').at(-1).body.clientOrderId;
        await page.locator('#trade-order-quantity').fill('2'); page.once('dialog', dialog => dialog.accept()); await page.locator('#trade-order-submit').click();
        await page.waitForFunction(() => document.getElementById('trade-order-feedback').textContent.includes('unresolved'));
        await page.locator('#trade-order-quantity').fill('1'); orderFailure = null;
        page.once('dialog', dialog => dialog.accept()); await page.locator('#trade-order-submit').click();
        await page.waitForFunction(() => document.getElementById('trade-order-feedback').textContent.includes('EXECUTED'));
        assert.equal(calls.filter(c => c.pathname === '/api/orders/buy').at(-1).body.clientOrderId, original);
    });

    await test('Market: fast stock selection cannot display an older chart response', async () => {
        historyDelay = true; await page.locator('#trading-refresh').click(); await page.locator('[data-symbol=TCS]').click();
        await page.waitForFunction(() => document.getElementById('market-chart-low').textContent.includes('2,975'));
        await delay(300); assert.equal(await page.locator('#market-selected-symbol').textContent(), 'TCS');
        assert((await page.locator('#market-chart-low').textContent()).includes('2,975'));
        historyDelay = false;
    });

    await test('Market: URL ?symbol=TCS pre-selects TCS; switching to INFY persists across refresh', async () => {
        await page.goto(baseURL + '/market.html?symbol=TCS');
        await marketReady();
        assert.equal(await page.locator('#market-selected-symbol').textContent(), 'TCS');
        await page.locator('[data-symbol=INFY]').click();
        await page.waitForFunction(() => document.getElementById('market-selected-symbol').textContent === 'INFY');
        await page.locator('#trading-refresh').click();
        await marketReady();
        assert.equal(await page.locator('#market-selected-symbol').textContent(), 'INFY');
    });

    await test('Market: invalid trading quantities never issue a POST', async () => {
        const count = calls.filter(c => c.pathname.startsWith('/api/orders/') && c.method === 'POST').length;
        for (const value of ['0', '-1', '1.5', '100001']) {
            await page.locator('#trade-order-quantity').fill(value);
            await page.locator('#trade-order-form').evaluate(form => form.dispatchEvent(new Event('submit', { cancelable: true })));
        }
        assert.equal(calls.filter(c => c.pathname.startsWith('/api/orders/') && c.method === 'POST').length, count);
        await page.locator('#trade-order-quantity').fill('1');
    });

    await test('Market: SELL cancellation sends nothing; confirmed SELL sends once', async () => {
        await page.locator('[data-market-side=SELL]').click();
        const count = calls.filter(c => c.pathname === '/api/orders/sell').length;
        page.once('dialog', dialog => dialog.dismiss()); await page.locator('#trade-order-submit').click();
        assert.equal(calls.filter(c => c.pathname === '/api/orders/sell').length, count);
        page.once('dialog', dialog => dialog.accept()); await page.locator('#trade-order-submit').click();
        await page.waitForFunction(() => document.getElementById('trade-order-feedback').textContent.startsWith('SELL 1 INFY: EXECUTED'));
        assert.equal(calls.filter(c => c.pathname === '/api/orders/sell').length, count + 1);
    });

    await test('Market: trade completion refreshes again after an older portfolio poll finishes', async () => {
        await marketReady(); slowPortfolio = true; tradeUpdatesPortfolio = true;
        const before = calls.filter(c => c.pathname === '/api/portfolio').length;
        await page.locator('#trading-refresh').click();
        await page.waitForTimeout(40);
        page.once('dialog', dialog => dialog.accept()); await page.locator('#trade-order-submit').click();
        await page.waitForFunction(() => document.getElementById('trade-order-balance').textContent.includes('95,000'));
        assert(calls.filter(c => c.pathname === '/api/portfolio').length >= before + 2);
        slowPortfolio = false; tradeUpdatesPortfolio = false;
    });

    await test('Market: duplicate refresh and timer tick cannot overlap a slow refresh', async () => {
        await marketReady(); historyDelay = true;
        const before = calls.filter(c => c.pathname === '/api/stocks').length;
        await page.locator('#trading-refresh').evaluate(button => { button.click(); button.dispatchEvent(new Event('click')); });
        await page.clock.fastForward(16000); await marketReady();
        assert.equal(calls.filter(c => c.pathname === '/api/stocks').length, before + 1);
        historyDelay = false;
    });

    await test('Market: hidden tab polling pauses; visible tab and BFCache restore polling', async () => {
        await page.evaluate(() => {
            window.qaHidden = true;
            Object.defineProperty(document, 'hidden', { configurable: true, get: () => window.qaHidden });
            document.dispatchEvent(new Event('visibilitychange'));
        });
        const before = calls.filter(c => c.pathname === '/api/stocks').length;
        await page.clock.fastForward(45000);
        assert.equal(calls.filter(c => c.pathname === '/api/stocks').length, before);
        await page.evaluate(() => { window.qaHidden = false; document.dispatchEvent(new Event('visibilitychange')); }); await marketReady();
        assert.equal(calls.filter(c => c.pathname === '/api/stocks').length, before + 1);
        await page.evaluate(() => { window.dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true })); window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true })); }); await marketReady();
        const restored = calls.filter(c => c.pathname === '/api/stocks').length;
        await page.clock.fastForward(16000); await marketReady();
        assert.equal(calls.filter(c => c.pathname === '/api/stocks').length, restored + 1);
    });

    await test('Market: disconnected APIs show errors and recover after reconnect', async () => {
        offline = true; await page.locator('#trading-refresh').click(); await marketReady();
        assert(await page.locator('#portfolio-loading-error').isVisible()); assert(await page.locator('#market-banner').isVisible());
        offline = false; await page.locator('#trading-refresh').click(); await marketReady();
        assert.equal(await page.locator('#portfolio-loading-error').isVisible(), false);
    });

    /* ---------- Account ---------- */
    portfolio = { ...portfolio, walletBalance: 100000, totalAccountEquity: 100000 };
    user = { ...user, virtualBalance: 100000 };
    await page.goto(baseURL + '/account.html');
    await page.waitForFunction(() => document.getElementById('user-username')?.textContent === 'qa_fixture');

    await test('Account: confirmed top-up refreshes balance; programmatic double submit sends once', async () => {
        await page.locator('#topup-amount').fill('1000');
        await page.locator('#topup-form').evaluate(form => { form.dispatchEvent(new Event('submit', { cancelable: true })); form.dispatchEvent(new Event('submit', { cancelable: true })); });
        await page.waitForFunction(() => document.getElementById('user-balance').textContent.includes('1,01,000'));
        assert.equal(calls.filter(c => c.pathname === '/api/payments/top-up').length, 1);
    });

    await test('Account: ambiguous top-up cannot change amount; same-amount retry preserves key', async () => {
        topupFailure = true; await page.locator('#topup-amount').fill('200'); await page.locator('#topup-form button').click();
        await page.waitForFunction(() => document.getElementById('tools-alert').textContent.includes('lost connection'));
        const original = calls.filter(c => c.pathname === '/api/payments/top-up').at(-1).key;
        const count = calls.filter(c => c.pathname === '/api/payments/top-up').length;
        await page.locator('#topup-amount').fill('300'); await page.locator('#topup-form button').click();
        await page.waitForFunction(() => document.getElementById('tools-alert').textContent.includes('unresolved'));
        assert.equal(calls.filter(c => c.pathname === '/api/payments/top-up').length, count);
        topupFailure = false; await page.locator('#topup-amount').fill('200'); await page.locator('#topup-form button').click();
        await page.waitForFunction(() => document.getElementById('tools-alert').textContent.includes('added'));
        assert.equal(calls.filter(c => c.pathname === '/api/payments/top-up').at(-1).key, original);
    });

    await test('Account: 409/503/retry-401 preserve key; FAILED clears key and allows smaller valid top-up', async () => {
        topupFailure = 'status409';
        await page.locator('#topup-amount').fill('250'); await page.locator('#topup-form button').click();
        await page.waitForFunction(() => document.getElementById('tools-alert').textContent.includes('Concurrent modification'));
        const k250 = calls.filter(c => c.pathname === '/api/payments/top-up').at(-1).key;

        topupFailure = 'status503';
        await page.locator('#topup-amount').fill('250'); await page.locator('#topup-form button').click();
        await page.waitForFunction(() => document.getElementById('tools-alert').textContent.includes('Settlement unavailable'));
        assert.equal(calls.filter(c => c.pathname === '/api/payments/top-up').at(-1).key, k250);

        topupFailure = 'status401';
        await page.locator('#topup-amount').fill('250'); await page.locator('#topup-form button').click();
        await page.waitForFunction(() => document.getElementById('tools-alert').textContent.includes('Session expired'));
        assert.equal(calls.filter(c => c.pathname === '/api/payments/top-up').at(-1).key, k250);

        topupFailure = 'failed';
        await page.locator('#topup-amount').fill('250'); await page.locator('#topup-form button').click();
        await page.waitForFunction(() => document.getElementById('tools-alert').textContent.includes('Wallet balance limit exceeded'));

        topupFailure = false;
        await page.locator('#topup-amount').fill('150'); await page.locator('#topup-form button').click();
        await page.waitForFunction(() => document.getElementById('tools-alert').textContent.includes('150'));
        assert.notEqual(calls.filter(c => c.pathname === '/api/payments/top-up').at(-1).key, k250);
    });

    await test('Account: new account cannot inherit another user pending top-up or order', async () => {
        await page.evaluate(() => {
            sessionStorage.setItem('stocksim.pendingOrder.900001', JSON.stringify({ id: crypto.randomUUID(), fingerprint: 'BUY|INFY|1' }));
            sessionStorage.setItem('stocksim.pendingTopUp.900001', JSON.stringify({ key: crypto.randomUUID(), amount: '200.00' }));
        });
        user = { ...user, id: 900002 };
        await page.reload();
        await page.waitForFunction(() => document.getElementById('user-username')?.textContent === 'qa_fixture');
        await page.locator('#topup-amount').fill('400'); await page.locator('#topup-form button').click();
        await page.waitForFunction(() => document.getElementById('tools-alert').textContent.includes('added'));
        await page.goto(baseURL + '/market.html');
        await marketReady();
        assert.equal(await page.locator('#trade-order-reconcile').isVisible(), false);
    });

    /* ---------- AI Assistant ---------- */
    await page.goto(baseURL + '/assistant.html');
    await page.waitForFunction(() => document.getElementById('assistant-welcome') && !document.getElementById('assistant-welcome').hidden);

    await test('AI Assistant: polished welcome state, safe bold markdown, zero XSS, friendly tool label, rate-limit recovery', async () => {
        assert.notEqual(await page.evaluate(() => document.activeElement.id), 'assistant-input');
        assert.equal(await page.locator('#assistant-welcome .prompt-card').count(), 4);
        assert.equal(await page.locator('#assistant-messages').isVisible(), false);
        const before = calls.filter(c => c.pathname.startsWith('/api/orders/') && c.method === 'POST').length;
        await page.locator('#assistant-input').fill('Preview buying 5 INFY'); await page.locator('#assistant-send').click();
        await page.waitForFunction(() => document.querySelectorAll('.chat-bubble-assistant').length === 1);
        await page.waitForFunction(() => document.querySelectorAll('.chat-bubble-assistant')[0]?.getAttribute('aria-busy') !== 'true');
        assert.equal(await page.locator('#assistant-welcome').isVisible(), false);
        assert.equal(await page.locator('#assistant-messages').isVisible(), true);
        assert.equal(await page.locator('#assistant-messages img').count(), 0);
        assert.equal(await page.locator('.chat-bubble-assistant strong').first().textContent(), '₹1,00,000.00');
        assert.equal(await page.locator('.chat-tool-chip').getAttribute('data-tool'), 'get_portfolio');
        assert((await page.locator('.chat-tool-chip').textContent()).includes('Portfolio'));
        assistantFailure = true; await page.locator('#assistant-input').fill('Wallet'); await page.locator('#assistant-send').click();
        await page.locator('#assistant-error').waitFor({ state: 'visible' }); assert.equal(await page.locator('#assistant-send').isEnabled(), true);
        assert.equal(calls.filter(c => c.pathname.startsWith('/api/orders/') && c.method === 'POST').length, before);
        assistantFailure = false;
        await page.locator('#assistant-new-btn').click();
        assert.equal(await page.locator('#assistant-welcome').isVisible(), true);
    });

    /* ---------- Seamless Multi-Page Navigation, Header Stability & Back/Forward ---------- */
    await test('Header alignment stays stationary across all 5 authenticated pages and Back/Forward works cleanly', async () => {
        await page.setViewportSize({ width: 1440, height: 900 });
        const navOrder = ['/dashboard.html', '/market.html', '/assistant.html', '/portfolio.html', '/account.html', '/dashboard.html'];
        await page.goto(baseURL + navOrder[0]);
        const measureHeader = () => page.evaluate(() => {
            const rect = sel => {
                const el = document.querySelector(sel);
                if (!el) return null;
                const r = el.getBoundingClientRect();
                return { left: Math.round(r.left), right: Math.round(r.right), width: Math.round(r.width) };
            };
            const main = document.getElementById('main');
            return {
                brand: rect('.site-header .brand'),
                nav: rect('#site-nav'),
                logout: rect('#logout-btn'),
                mainOpacity: main ? getComputedStyle(main).opacity : null,
                headerVt: getComputedStyle(document.querySelector('.site-header')).viewTransitionName
            };
        });
        const baseline = await measureHeader();
        const supportsVt = await page.evaluate(() => 'viewTransitionName' in document.documentElement.style);
        if (supportsVt) assert.equal(baseline.headerVt, 'site-header');
        const waitForTransitionSettled = () => page.waitForFunction(() => {
            const m = document.getElementById('main');
            return m && !m.classList.contains('vt-fallback-enter');
        });
        for (let i = 1; i < navOrder.length; i++) {
            await page.locator(`#site-nav a[href="${navOrder[i]}"]`).click();
            await page.waitForURL('**' + navOrder[i]);
            await waitForTransitionSettled();
            const cur = await measureHeader();
            assert(Math.abs(cur.brand.left - baseline.brand.left) <= 1, `Brand shifted on ${navOrder[i]}: ${cur.brand.left} vs ${baseline.brand.left}`);
            assert(Math.abs(cur.nav.left - baseline.nav.left) <= 1, `Nav shifted on ${navOrder[i]}: ${cur.nav.left} vs ${baseline.nav.left}`);
            assert(Math.abs(cur.logout.right - baseline.logout.right) <= 1, `Logout shifted on ${navOrder[i]}: ${cur.logout.right} vs ${baseline.logout.right}`);
            assert.equal(cur.mainOpacity, '1');
        }
        // Browser Back and Forward verification
        await page.goBack();
        await page.waitForURL('**/account.html');
        await waitForTransitionSettled();
        assert.equal(await page.evaluate(() => getComputedStyle(document.getElementById('main')).opacity), '1');
        await page.goForward();
        await page.waitForURL('**/dashboard.html');
        await waitForTransitionSettled();
        assert.equal(await page.evaluate(() => getComputedStyle(document.getElementById('main')).opacity), '1');
    });

    /* ---------- Portfolio + Extreme Data Responsive & Accessibility Matrix across ALL 5 Pages ---------- */
    stocks = stocks.map(s => ({ ...s, companyName: 'LongCompanyName'.repeat(8), currentPrice: 9999999999.99 }));
    portfolio = {
        walletBalance: 999999999999.99, totalInvestedValue: 99999999999.99, totalCurrentMarketValue: 109999999999.99,
        totalAccountEquity: 1109999999999.98, totalRealizedPnl: 12540.50, totalUnrealizedPnl: -9999999999.99, totalPnl: -9999987459.49,
        holdings: [{ symbol: 'INFY', companyName: stocks[0].companyName, quantity: 100000, averageCost: 9999999999.99, currentPrice: 9999999999.99, currentMarketValue: 999999999999.99, unrealizedPnl: -9999999999.99 }]
    };

    const pagesToAudit = [
        { slug: 'home', url: '/index.html', waitFn: () => document.getElementById('demo-price')?.textContent.includes('₹') },
        { slug: 'dashboard', url: '/dashboard.html', waitFn: () => document.getElementById('dash-holdings-body')?.children.length > 0 },
        { slug: 'market', url: '/market.html', waitFn: () => document.getElementById('market-selected-symbol')?.textContent === 'INFY' },
        { slug: 'portfolio', url: '/portfolio.html', waitFn: () => document.getElementById('live-holdings-body')?.children.length > 0 },
        { slug: 'assistant', url: '/assistant.html', waitFn: () => document.getElementById('assistant-welcome') && !document.getElementById('assistant-welcome').hidden },
        { slug: 'account', url: '/account.html', waitFn: () => document.getElementById('user-username')?.textContent === 'qa_fixture' }
    ];

    const layouts = [], accessibility = [];
    for (const p of pagesToAudit) {
        await page.goto(baseURL + p.url);
        await page.waitForFunction(p.waitFn);
        for (const theme of ['light', 'dark']) {
            await page.evaluate(t => {
                document.documentElement.classList.add('theme-switching');
                document.documentElement.dataset.theme = t;
                document.dispatchEvent(new Event('themechange'));
                void document.documentElement.offsetHeight;
                document.documentElement.classList.remove('theme-switching');
            }, theme);
            for (const width of [1440, 1280, 768, 390, 360]) {
                await page.setViewportSize({ width, height: 900 });
                const measurement = await page.evaluate(() => ({ width: innerWidth, scrollWidth: document.documentElement.scrollWidth }));
                layouts.push({ page: p.slug, theme, ...measurement });
                await test(`${p.slug} ${theme} ${width}px: no page overflow`, async () => assert(measurement.scrollWidth <= width, `scrollWidth ${measurement.scrollWidth} > ${width}`));
                if ([1440, 768, 360].includes(width) && (theme === 'light' || width === 1440 || width === 360)) {
                    await page.screenshot({ path: path.join(__dirname, `screenshots/multipage-${p.slug}-${theme}-${width}.png`), fullPage: true });
                }
            }
            await page.setViewportSize({ width: 1440, height: 900 });
            const axe = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21aa']).analyze();
            accessibility.push({ page: p.slug, theme, violations: axe.violations.map(v => ({ id: v.id, impact: v.impact, help: v.help, nodes: v.nodes.map(n => n.target) })) });
            await test(`${p.slug} ${theme}: axe WCAG A/AA has no violations`, async () => assert.deepEqual(axe.violations.map(v => v.id), []));
        }
    }

    await page.setViewportSize({ width: 390, height: 900 });
    await page.goto(baseURL + '/market.html');
    await marketReady();
    await test('Mobile menu Escape restores focus; mobile Sign out exists; theme toggle persists over reload', async () => {
        await page.locator('.menu-btn').click();
        assert(await page.locator('#site-nav .nav-mobile-signout').isVisible());
        await page.locator('#site-nav a').first().focus(); await page.keyboard.press('Escape');
        assert.equal(await page.locator('.menu-btn').getAttribute('aria-expanded'), 'false');
        assert.equal(await page.evaluate(() => document.activeElement.classList.contains('menu-btn')), true);
        await page.locator('[data-theme-toggle]').click();
        const theme = await page.evaluate(() => document.documentElement.dataset.theme);
        await page.reload(); await marketReady();
        assert.equal(await page.evaluate(() => document.documentElement.dataset.theme), theme);
    });

    await test('No uncaught JavaScript exceptions', async () => assert.deepEqual(errors, []));
    const report = { engine, browser: await browser.version(), fixtureOnly: true, initial, afterFiveRefreshes, results, layouts, accessibility, uncaughtExceptions: errors, consoleErrors };
    await fs.writeFile(path.join(__dirname, `frontend-${engine}-results.json`), JSON.stringify(report, null, 2));
    console.log(JSON.stringify({ total: results.length, passed: results.filter(r => r.status === 'PASS').length, failed: results.filter(r => r.status === 'FAIL'), uncaughtExceptions: errors }, null, 2));
    await browser.close(); await new Promise(resolve => server.close(resolve));
    if (results.some(r => r.status === 'FAIL')) process.exitCode = 1;
}
main().catch(error => { console.error(error); process.exitCode = 1; });

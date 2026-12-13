/* StockSim shared bootstrap — loaded on every authenticated page.
   Sets up the StockSim global, fetches current user, highlights active nav,
   handles mobile drawer & logout, and exposes formatters/CSRF/request helpers. */
var StockSim = window.StockSim || {};

StockSim.inr = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', minimumFractionDigits: 2, maximumFractionDigits: 2 });
StockSim.formatINR = function (n) { return StockSim.inr.format(Number(n) || 0); };
StockSim.signedINR = function (n) {
    var v = Number(n) || 0;
    return (v > 0 ? '+\u2060' : v < 0 ? '−\u2060' : '') + StockSim.inr.format(Math.abs(v));
};
StockSim.initials = function (name) {
    return (name || '?').trim().split(/\s+/).slice(0, 2).map(function (p) { return p.charAt(0).toUpperCase(); }).join('');
};
StockSim.csrf = function () {
    var m = document.cookie.match(/(?:^|;\s*)XSRF-TOKEN=([^;]+)/);
    return m ? decodeURIComponent(m[1]) : '';
};
StockSim._inflightControllers = new Set();
window.addEventListener('pagehide', function () {
    StockSim._inflightControllers.forEach(function (c) {
        try { c.abort(); } catch (_) {}
    });
    StockSim._inflightControllers.clear();
});
StockSim.request = function (url, options) {
    options = options || {};
    var method = (options.method || 'GET').toUpperCase();
    var headers = Object.assign({ Accept: 'application/json' }, options.headers || {});
    if (method !== 'GET' && method !== 'HEAD') {
        headers['Content-Type'] = 'application/json';
        headers['X-XSRF-TOKEN'] = StockSim.csrf();
    }
    var controller = new AbortController();
    var timeout = window.setTimeout(function () { controller.abort(); }, 15000);
    if (!options.signal) StockSim._inflightControllers.add(controller);
    var signal = options.signal || controller.signal;
    return fetch(url, Object.assign({ credentials: 'same-origin' }, options, { headers: headers, signal: signal }))
        .then(function (res) {
            return res.text().then(function (t) {
                var body = null;
                try { body = t ? JSON.parse(t) : null; } catch (_) { body = null; }
                if (!res.ok) {
                    var msg = (body && typeof body.message === 'string' && body.message) ||
                        (body && typeof body.error === 'string' && body.error) ||
                        ('Request failed (HTTP ' + res.status + ')');
                    if (res.status === 401) msg = 'Session expired. Please sign in again.';
                    if (res.status === 403) msg = 'Request denied. Refresh the page and try again.';
                    var err = new Error(msg);
                    err.status = res.status;
                    err.body = body;
                    throw err;
                }
                if (t && body === null) {
                    throw new Error('Unexpected server response. Check order status before retrying.');
                }
                return body;
            });
        })
        .finally(function () {
            window.clearTimeout(timeout);
            StockSim._inflightControllers.delete(controller);
        });
};

StockSim.showPageAlert = function (message, ok) {
    var box = document.getElementById('tools-alert') || document.getElementById('page-alert');
    if (!box) return;
    box.textContent = message;
    box.className = 'alert ' + (ok ? 'alert-success' : 'alert-error');
    box.hidden = false;
};

StockSim._redirectingToLogin = false;

// Single profile fetch initiated immediately on script evaluation
StockSim.currentUser = fetch('/api/user/me', { credentials: 'same-origin', headers: { 'X-XSRF-TOKEN': StockSim.csrf() } })
    .then(function (res) {
        if (!res.ok) {
            if (res.status === 401) {
                StockSim._redirectingToLogin = true;
                window.location.replace('/login.html');
                return null;
            }
            throw new Error('Could not load your account. Refresh to try again.');
        }
        return res.json();
    })
    .catch(function (err) {
        if (!StockSim._redirectingToLogin) {
            StockSim._userLoadError = err.message || 'Could not load your account. Refresh to try again.';
        }
        return null;
    });

window.StockSim = StockSim;

/* ---------- Shared Progressive Page Transitions ---------- */
(function () {
    var PUBLIC_PATHS = ['/', '/index.html', '/login.html', '/register.html', '/forgot-password.html', '/reset-password.html', '/verify-email.html'];
    var reducedMotion = function () {
        return !!(window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches);
    };
    var nativeRevealHandled = false;

    function safelySkip(vt) {
        if (!vt) return;
        if (vt.ready && vt.ready.catch) vt.ready.catch(function () {});
        if (vt.finished && vt.finished.catch) vt.finished.catch(function () {});
        if (vt.skipTransition) vt.skipTransition();
    }

    // Never animate private financial content into a logged-out or public page
    window.addEventListener('pageswap', function (event) {
        if (!event || !event.viewTransition) return;
        if (reducedMotion() || StockSim._redirectingToLogin) {
            safelySkip(event.viewTransition);
            return;
        }
        try {
            var targetUrl = event.activation && event.activation.entry && event.activation.entry.url;
            if (targetUrl) {
                var destPath = new URL(targetUrl).pathname;
                if (PUBLIC_PATHS.indexOf(destPath) !== -1) {
                    safelySkip(event.viewTransition);
                }
            }
        } catch (_) {}
    });

    // Skip duplicate animation right after the branded login overlay transition
    window.addEventListener('pagereveal', function (event) {
        if (!event || !event.viewTransition) return;
        nativeRevealHandled = true;
        var fromLogin = false;
        try {
            if (sessionStorage.getItem('stocksim.fromLogin') === '1') {
                sessionStorage.removeItem('stocksim.fromLogin');
                fromLogin = true;
            }
        } catch (_) {}
        if (fromLogin || reducedMotion()) {
            safelySkip(event.viewTransition);
        }
    });

    function runFallbackEnter() {
        var main = document.getElementById('main');
        if (!main || reducedMotion() || nativeRevealHandled) return;
        try {
            if (sessionStorage.getItem('stocksim.fromLogin') === '1') {
                sessionStorage.removeItem('stocksim.fromLogin');
                return;
            }
        } catch (_) {}
        // Only run CSS fallback when native cross-document View Transitions did not fire
        if (typeof CSS !== 'undefined' && CSS.supports && CSS.supports('view-transition-name: page-content') && 'onpagereveal' in window) {
            return;
        }
        main.classList.add('vt-fallback-enter');
        main.addEventListener('animationend', function onEnd() {
            main.classList.remove('vt-fallback-enter');
            main.removeEventListener('animationend', onEnd);
        });
    }

    document.addEventListener('DOMContentLoaded', runFallbackEnter);
    window.addEventListener('pageshow', function (event) {
        var main = document.getElementById('main');
        if (main && event.persisted) main.classList.remove('vt-fallback-enter');
    });
}());

document.addEventListener('DOMContentLoaded', function () {
    /* -- Mobile nav -- */
    var menuBtn = document.querySelector('.menu-btn');
    var nav = document.getElementById('site-nav');
    if (menuBtn && nav) {
        function closeNav(restoreFocus) {
            nav.classList.remove('open');
            menuBtn.setAttribute('aria-expanded', 'false');
            menuBtn.setAttribute('aria-label', 'Open menu');
            if (restoreFocus) menuBtn.focus();
        }
        menuBtn.addEventListener('click', function () {
            var open = nav.classList.toggle('open');
            menuBtn.setAttribute('aria-expanded', String(open));
            menuBtn.setAttribute('aria-label', open ? 'Close menu' : 'Open menu');
        });
        nav.querySelectorAll('a').forEach(function (a) {
            a.addEventListener('click', function () { closeNav(false); });
        });
        nav.addEventListener('keydown', function (e) {
            if (e.key !== 'Escape' || !nav.classList.contains('open')) return;
            closeNav(true);
        });
    }

    /* -- Highlight current nav link -- */
    var path = window.location.pathname.replace(/\/$/, '') || '/dashboard.html';
    if (nav) {
        nav.querySelectorAll('a[href]').forEach(function (a) {
            var href = a.getAttribute('href').replace(/\/$/, '');
            if (href === path || (path === '' && href === '/dashboard.html')) {
                a.setAttribute('aria-current', 'page');
            } else {
                a.removeAttribute('aria-current');
            }
        });
    }

    /* -- Populate authenticated user info -- */
    function formatDate(v) {
        if (!v) return 'Not available';
        var d = Array.isArray(v) ? new Date(v[0], v[1] - 1, v[2]) : new Date(v);
        return isNaN(d) ? 'Not available' : d.toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric' });
    }
    function set(id, text) { var el = document.getElementById(id); if (el) el.textContent = text; }

    var hour = new Date().getHours();
    var greetEl = document.getElementById('greeting');
    if (greetEl) greetEl.textContent = hour < 12 ? 'Good morning' : hour < 17 ? 'Good afternoon' : 'Good evening';

    StockSim.currentUser.then(function (user) {
        if (StockSim._redirectingToLogin) return;
        if (!user) {
            set('user-name', 'Account unavailable');
            StockSim.showPageAlert(StockSim._userLoadError || 'Could not load your account. Refresh to try again.', false);
            return;
        }
        set('user-name', user.name);
        set('user-chip-name', user.username);
        var chipNameEl = document.getElementById('user-chip-name');
        if (chipNameEl) chipNameEl.title = user.username;
        set('user-initials', StockSim.initials(user.name));
        set('user-balance', StockSim.formatINR(Number(user.virtualBalance) || 0));
        set('user-username', user.username);
        set('user-email', user.email);
        set('user-since', formatDate(user.createdAt));
        set('user-public-id', user.publicUserId || 'Not assigned');
        set('user-email-status', user.emailVerified ? 'Verified' : 'Not verified');
        var nameInput = document.getElementById('profile-name');
        if (nameInput) nameInput.value = user.name;
    });

    /* -- Logout -- */
    function logout(e) {
        e.preventDefault();
        fetch('/api/auth/logout', { method: 'POST', credentials: 'same-origin', headers: { 'X-XSRF-TOKEN': StockSim.csrf() } })
            .then(function (res) {
                if (!res.ok) throw new Error('Sign out failed. Please try again.');
                window.location.href = '/';
            })
            .catch(function (err) {
                StockSim.showPageAlert(err.message || 'Could not sign out. Check your connection and try again.', false);
                var box = document.getElementById('tools-alert') || document.getElementById('page-alert');
                if (box) box.scrollIntoView({ block: 'center' });
            });
    }
    document.querySelectorAll('#logout-btn, #logout-btn-sm, [data-logout]').forEach(function (btn) {
        btn.addEventListener('click', logout);
    });
});

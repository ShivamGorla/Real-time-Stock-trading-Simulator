/* Auth pages and dashboard. Endpoints unchanged:
   POST /api/auth/register (JSON), POST /api/auth/login (form), POST /api/auth/logout, GET /api/user/me */
document.addEventListener('DOMContentLoaded', function () {

    var inr = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', minimumFractionDigits: 2, maximumFractionDigits: 2 });

    function getCsrfToken() {
        var match = document.cookie.match(/(?:^|; )XSRF-TOKEN=([^;]+)/);
        return match ? decodeURIComponent(match[1]) : '';
    }

    function showAlert(el, text) { el.textContent = text; el.hidden = false; }
    function hideAlert(el) { if (el) { el.hidden = true; el.textContent = ''; } }

    function setBusy(btn, busy, busyText) {
        if (!btn.dataset.label) btn.dataset.label = btn.textContent;
        btn.disabled = busy;
        btn.setAttribute('aria-busy', String(busy));
        btn.textContent = busy ? busyText : btn.dataset.label;
    }

    function setFieldError(input, hasError) {
        var field = input.closest('.field');
        if (!field) return;
        field.classList.toggle('has-error', hasError);
        input.setAttribute('aria-invalid', String(hasError));
        var msg = field.querySelector('.field-error');
        if (msg) {
            if (!msg.id) msg.id = input.id + '-error';
            input.setAttribute('aria-describedby', [input.dataset.hint, hasError ? msg.id : ''].filter(Boolean).join(' '));
        }
    }

    // Remember any hint ids so error toggling keeps them
    document.querySelectorAll('.input[aria-describedby]').forEach(function (i) { i.dataset.hint = i.getAttribute('aria-describedby'); });

    // Clear a field's error as soon as the person edits it
    document.querySelectorAll('.input').forEach(function (input) {
        input.addEventListener('input', function () { setFieldError(input, false); });
    });

    // Show / hide password
    document.querySelectorAll('[data-reveal]').forEach(function (btn) {
        btn.addEventListener('click', function () {
            var input = document.getElementById(btn.dataset.reveal);
            var show = input.type === 'password';
            input.type = show ? 'text' : 'password';
            btn.textContent = show ? 'Hide' : 'Show';
            btn.setAttribute('aria-pressed', String(show));
            btn.setAttribute('aria-label', (show ? 'Hide ' : 'Show ') + 'password');
        });
    });

    /* ---------- Register ---------- */
    var registerForm = document.getElementById('register-form');
    if (registerForm) {
        var emailVerificationRequired = false;
        fetch('/api/auth/registration-mode', { credentials: 'same-origin' })
            .then(function (r) { return r.ok ? r.json() : null; })
            .then(function (cfg) {
                if (cfg && cfg.emailVerificationRequired) {
                    emailVerificationRequired = true;
                    ['name', 'username', 'password', 'confirmPassword'].forEach(function (id) {
                        var el = document.getElementById(id);
                        if (el) {
                            el.required = false;
                            var field = el.closest('.field');
                            if (field) field.hidden = true;
                        }
                    });
                    var submitBtn = registerForm.querySelector('[type="submit"]');
                    if (submitBtn) submitBtn.textContent = 'Continue with email';
                }
            })
            .catch(function () {});

        registerForm.addEventListener('submit', function (e) {
            e.preventDefault();
            if (registerForm.querySelector('[type="submit"]').disabled) return;
            var errorDiv = document.getElementById('form-error');
            hideAlert(errorDiv);

            if (emailVerificationRequired) {
                var emailInput = document.getElementById('email');
                var badEmail = !emailInput.checkValidity() || !emailInput.value.trim();
                setFieldError(emailInput, badEmail);
                if (badEmail) { emailInput.focus(); return; }
                var initBtn = registerForm.querySelector('[type="submit"]');
                setBusy(initBtn, true, 'Submitting…');
                fetch('/api/auth/register/initiate', {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': getCsrfToken() },
                    body: JSON.stringify({ email: emailInput.value.trim() })
                }).then(function (res) {
                    if (res.ok) {
                        window.location.href = '/login.html?registered=true';
                        return;
                    }
                    return res.json().catch(function () { return {}; }).then(function (err) {
                        showAlert(errorDiv, err.error || err.message || 'Could not process registration.');
                        setBusy(initBtn, false);
                    });
                }).catch(function () {
                    showAlert(errorDiv, 'Can’t reach the server right now. Check your connection and try again.');
                    setBusy(initBtn, false);
                });
                return;
            }

            var f = {
                name: document.getElementById('name'),
                username: document.getElementById('username'),
                email: document.getElementById('email'),
                password: document.getElementById('password'),
                confirmPassword: document.getElementById('confirmPassword')
            };
            var firstBad = null;
            Object.keys(f).forEach(function (k) {
                var input = f[k];
                var bad = !input.checkValidity() || (k !== 'password' && k !== 'confirmPassword' && !input.value.trim());
                if (k === 'confirmPassword') bad = !input.value || input.value !== f.password.value;
                setFieldError(input, bad);
                if (bad && !firstBad) firstBad = input;
            });
            if (firstBad) { firstBad.focus(); return; }

            var btn = registerForm.querySelector('[type="submit"]');
            setBusy(btn, true, 'Creating account…');

            fetch('/api/auth/register', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': getCsrfToken() },
                body: JSON.stringify({
                    name: f.name.value.trim(),
                    username: f.username.value.trim(),
                    email: f.email.value.trim(),
                    password: f.password.value,
                    confirmPassword: f.confirmPassword.value
                })
            }).then(function (res) {
                if (res.ok) {
                    window.location.href = '/login.html?registered=true';
                    return;
                }
                return res.json().catch(function () { return {}; }).then(function (err) {
                    var msg = err.error || err.message;
                    if (!msg && err.errors && typeof err.errors === 'object') {
                        msg = Object.values(err.errors).join(' ');
                    }
                    showAlert(errorDiv, msg || 'We couldn’t create your account. Check the details above and try again.');
                    setBusy(btn, false);
                });
            }).catch(function () {
                showAlert(errorDiv, 'Can’t reach the server. Check that StockSim is running and try again.');
                setBusy(btn, false);
            });
        });
    }

    /* ---------- Login ---------- */
    var loginForm = document.getElementById('login-form');
    if (loginForm) {
        var params = new URLSearchParams(window.location.search);
        if (params.get('registered') === 'true') {
            showAlert(document.getElementById('form-success'),
                'If registration can be completed using the supplied details, you can sign in or follow any verification instructions for your account.');
        } else if (params.get('passwordChanged') === 'true') {
            showAlert(document.getElementById('form-success'),
                'Password updated. Sign in again with your new password.');
        }

        loginForm.addEventListener('submit', function (e) {
            e.preventDefault();
            if (loginForm.querySelector('[type="submit"]').disabled) return;
            var errorDiv = document.getElementById('form-error');
            hideAlert(errorDiv);

            var user = document.getElementById('username');
            var pass = document.getElementById('password');
            setFieldError(user, !user.value.trim());
            setFieldError(pass, !pass.value);
            if (!user.value.trim()) { user.focus(); return; }
            if (!pass.value) { pass.focus(); return; }

            var btn = loginForm.querySelector('[type="submit"]');
            setBusy(btn, true, 'Signing in…');

            var formData = new URLSearchParams();
            formData.append('username', user.value.trim());
            formData.append('password', pass.value);

            fetch('/api/auth/login', {
                method: 'POST',
                headers: { 'Content-Type': 'application/x-www-form-urlencoded', 'X-XSRF-TOKEN': getCsrfToken() },
                body: formData.toString()
            }).then(function (res) {
                if (res.ok) {
                    var reduced = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
                    var overlay = document.getElementById('login-success-overlay');
                    if (overlay && !reduced) {
                        try { sessionStorage.setItem('stocksim.fromLogin', '1'); } catch (_) {}
                        overlay.setAttribute('aria-hidden', 'false');
                        overlay.classList.add('is-active');
                        setTimeout(function () {
                            window.location.href = '/dashboard.html';
                        }, 520);
                    } else {
                        window.location.href = '/dashboard.html';
                    }
                } else if (res.status === 403) {
                    return res.json().catch(function () { return null; }).then(function (body) {
                        if (body && body.code === 'EMAIL_NOT_VERIFIED') {
                            showAlert(errorDiv, body.error || 'Please verify your email first. Check your inbox for the link, or request a new one from the Forgot password page.');
                        } else if (body && body.code === 'CSRF_INVALID') {
                            showAlert(errorDiv, body.error || 'Your security token expired or is missing. Refresh the page and try again.');
                        } else {
                            showAlert(errorDiv, (body && body.error) || 'Sign in was blocked (HTTP 403). Refresh the page and try again.');
                        }
                        pass.value = '';
                        setBusy(btn, false);
                    });
                } else if (res.status === 401) {
                    showAlert(errorDiv, 'That username and password don’t match. Check both and try again.');
                    pass.value = '';
                    pass.focus();
                    setBusy(btn, false);
                } else {
                    showAlert(errorDiv, 'Sign in is unavailable (HTTP ' + res.status + '). Please try again.');
                    setBusy(btn, false);
                }
            }).catch(function () {
                showAlert(errorDiv, 'Can’t reach the server. Check that StockSim is running and try again.');
                setBusy(btn, false);
            });
        });
    }

    /* ---------- Dashboard ---------- */
    var dashboardProfile = document.getElementById('dashboard-profile');
    if (dashboardProfile) {
        var hour = new Date().getHours();
        document.getElementById('greeting').textContent =
            hour < 12 ? 'Good morning' : hour < 17 ? 'Good afternoon' : 'Good evening';

        function formatDate(v) {
            if (!v) return 'Not available';
            var d = Array.isArray(v) ? new Date(v[0], v[1] - 1, v[2]) : new Date(v);
            return isNaN(d) ? 'Not available' : d.toLocaleDateString('en-IN', { day: 'numeric', month: 'short', year: 'numeric' });
        }
        function initials(name) {
            return (name || '?').trim().split(/\s+/).slice(0, 2).map(function (p) { return p.charAt(0).toUpperCase(); }).join('');
        }

        StockSim.currentUser = fetch('/api/user/me', { headers: { 'X-XSRF-TOKEN': getCsrfToken() } })
            .then(function (res) {
                if (!res.ok) {
                    if (res.status === 401) window.location.href = '/login.html';
                    throw new Error('Could not load your account. Refresh to try again.');
                }
                return res.json();
            })
            .then(function (user) {
                document.getElementById('user-name').textContent = user.name;
                document.getElementById('user-chip-name').textContent = user.username;
                document.getElementById('user-initials').textContent = initials(user.name);
                document.getElementById('user-balance').textContent = inr.format(Number(user.virtualBalance) || 0);
                document.getElementById('user-username').textContent = user.username;
                document.getElementById('user-email').textContent = user.email;
                document.getElementById('user-since').textContent = formatDate(user.createdAt);
                var pid = document.getElementById('user-public-id');
                if (pid) pid.textContent = user.publicUserId || 'Not assigned';
                var ev = document.getElementById('user-email-status');
                if (ev) ev.textContent = user.emailVerified ? 'Verified' : 'Not verified';
                var profileName = document.getElementById('profile-name');
                if (profileName) profileName.value = user.name;
                return user;
            })
            .catch(function (err) {
                document.getElementById('user-name').textContent = 'Account unavailable';
                var alert = document.getElementById('tools-alert');
                if (alert) { alert.textContent = err.message; alert.className = 'alert alert-error'; alert.hidden = false; }
                return null;
            });

        function logout(e) {
            e.preventDefault();
            fetch('/api/auth/logout', { method: 'POST', headers: { 'X-XSRF-TOKEN': getCsrfToken() } })
                .then(function (res) {
                    if (!res.ok) throw new Error('Sign out failed. Please try again.');
                    window.location.href = '/';
                }).catch(function (err) {
                    var alert = document.getElementById('tools-alert');
                    alert.textContent = err.message || 'Could not sign out. Check your connection and try again.';
                    alert.className = 'alert alert-error'; alert.hidden = false;
                    alert.scrollIntoView({ block: 'center' });
                });
        }
        document.getElementById('logout-btn').addEventListener('click', logout);
        var smBtn = document.getElementById('logout-btn-sm');
        if (smBtn) { smBtn.hidden = false; smBtn.addEventListener('click', logout); }
    }
});

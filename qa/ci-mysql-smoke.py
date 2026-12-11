#!/usr/bin/env python3
"""No-dependency smoke test. ONLY for ephemeral GitHub Actions MySQL 'stocksim_ci'."""
import http.cookiejar
import json
import secrets
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from decimal import Decimal

BASE = "http://127.0.0.1:18080"
cookies = http.cookiejar.CookieJar()
client = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cookies))


def fetch(path, method="GET", payload=None, *, expected=200, extra=None, form=False):
    headers = dict(extra or {})
    data = None
    if payload is not None:
        if form:
            data = urllib.parse.urlencode(payload).encode()
            headers["Content-Type"] = "application/x-www-form-urlencoded"
        else:
            data = json.dumps(payload).encode()
            headers["Content-Type"] = "application/json"
    if method not in ("GET", "HEAD"):
        xsrf = next((urllib.parse.unquote(c.value) for c in cookies if c.name == "XSRF-TOKEN"), None)
        if not xsrf:
            raise AssertionError("Missing CSRF cookie")
        headers["X-XSRF-TOKEN"] = xsrf
    req = urllib.request.Request(BASE + path, data=data, headers=headers, method=method)
    try:
        with client.open(req, timeout=10) as response:
            status = response.status
            content_type = response.headers.get("Content-Type", "")
            raw = response.read()
    except urllib.error.HTTPError as err:
        status, content_type, raw = err.code, err.headers.get("Content-Type", ""), err.read()
    if status != expected:
        raise AssertionError(f"{method} {path}: expected HTTP {expected}, got {status}; body={raw[:300]!r}")
    if "application/json" in content_type and raw:
        return json.loads(raw)
    return raw


def wait_ready():
    end = time.monotonic() + 85
    while time.monotonic() < end:
        try:
            with urllib.request.urlopen(BASE + "/api/health", timeout=2) as response:
                if response.status == 200:
                    return
        except (urllib.error.URLError, TimeoutError):
            pass
        time.sleep(1)
    raise AssertionError("Packaged StockSim server did not become healthy within the smoke test budget")


def main():
    # This test is intended for CI's freshly provisioned MySQL only.
    if sys.argv[1:] == ["--health-only"]:
        wait_ready()
        print("PASS: production-profile startup and MySQL schema validation")
        return
    if sys.argv[1:]:
        raise SystemExit("Unknown arguments")

    wait_ready()
    fetch("/register.html")
    name = "ci_" + secrets.token_hex(5)
    password = "Qa9!" + secrets.token_hex(12)
    fetch("/api/auth/register", "POST", {
        "name": "CI Disposable User", "username": name, "email": name + "@example.invalid",
        "password": password, "confirmPassword": password,
    }, expected=201)
    fetch("/login.html")
    fetch("/api/auth/login", "POST", {"username": name, "password": password}, form=True)
    fetch("/dashboard.html")

    user = fetch("/api/user/me")
    assert user["username"] == name and Decimal(str(user["virtualBalance"])) == Decimal("100000.00")
    wallet = fetch("/api/wallet")
    assert Decimal(str(wallet["balance"])) == Decimal("100000.00")
    stocks = fetch("/api/stocks")
    assert any(s["symbol"] == "INFY" for s in stocks)

    key = "ci_" + secrets.token_hex(10)
    topup = fetch("/api/payments/top-up", "POST", {"amount": 1000}, extra={"Idempotency-Key": key})
    replay = fetch("/api/payments/top-up", "POST", {"amount": 1000}, extra={"Idempotency-Key": key})
    assert topup["status"] == "SUCCESS" and topup["id"] == replay["id"]
    assert Decimal(str(fetch("/api/wallet")["balance"])) == Decimal("101000.00")

    buy = fetch("/api/orders/buy", "POST",
                {"clientOrderId": str(uuid.uuid4()), "symbol": "INFY", "quantity": 1}, expected=201)
    assert buy["status"] == "EXECUTED" and Decimal(str(buy["executionPrice"])) > 0
    portfolio = fetch("/api/portfolio")
    assert any(h["symbol"] == "INFY" and h["quantity"] == 1 for h in portfolio["holdings"])

    sell = fetch("/api/orders/sell", "POST",
                 {"clientOrderId": str(uuid.uuid4()), "symbol": "INFY", "quantity": 1}, expected=201)
    assert sell["status"] == "EXECUTED"
    portfolio = fetch("/api/portfolio")
    assert all(h["symbol"] != "INFY" or h["quantity"] == 0 for h in portfolio["holdings"])

    assert len(fetch("/api/reports/portfolio?format=csv")) > 15
    assert len(fetch("/api/reports/trading-history?format=pdf")) > 100
    fetch("/api/auth/logout", "POST", {})
    fetch("/api/user/me", expected=401)
    print("PASS: MySQL registration, login, CSRF, initial wallet, top-up idempotency, BUY/SELL, portfolio, reports and logout")


if __name__ == "__main__":
    main()

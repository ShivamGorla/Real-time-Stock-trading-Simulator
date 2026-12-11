# Current QA status (post-merge Boot 4.1.3 candidate)
Date: 2026-12-11. GitHub Actions workflow: `Java and frontend verification` + local Windows verification on `chore/post-merge-production-hardening`.

## Verified after final order-history sorting correction

- **Java 21 & Spring Boot 4.1.3 (`mvn clean package`):** **PASS, 253 tests**, 0 failures, 0 errors, 0 skipped. Includes `OrderRepository.findByUserOrderByCreatedAtDescIdDesc` deterministic `createdAt DESC, id DESC` sorting and tied-timestamp regression coverage in `OrderServiceTest` (up from 252).
- Targeted `OrderServiceTest` + `OrderControllerTest`: **PASS, 25 tests**, 0 failures, 0 errors, 0 skipped.
- Spring Boot executable JAR (`target/simulator-0.1.0.jar`) rebuilt cleanly.
- Production JavaScript syntax checks (`node --check`): **PASS** (all 11 static scripts).
- **Live `/api/orders` descending check (`stocksim_smoke_test` + rebuilt Boot 4.1.3 JAR):** **PASS**.

## Verified on Boot 4.1.3 candidate prior to final sorting correction

- GitHub Actions MySQL 8.4 **ephemeral** service + executable JAR: PASS registration, CSRF/login, initial wallet, virtual top-up idempotency, BUY/SELL settlement, portfolio, CSV/PDF reports, and logout (`--spring.profiles.active=prod` `ddl-auto=validate` boot also PASS).
- **Local live MySQL (`stocksim_smoke_test`) + packaged Boot 4.1.3 JAR:**
  - `qa/live-qa.cjs`: **11/11 PASS** (registration, login transition, wallet/ledger, idempotent top-ups, BUY/SELL settlement, portfolio/holdings, order reconciliation, all 8 CSV/PDF reports, profile/password updates, logout, cross-user isolation).
  - `qa/nonzero-pnl-qa.cjs`: **PASS** (natural market tick round-trip, nonzero realized P&L matched across UI, portfolio API, and MySQL).
- **Live Groq AI on Boot 4.1.3:** Provider `/models` auth HTTP **200**; all **6/6** registered read-only tools (`get_wallet_balance`, `get_portfolio`, `get_holdings`, `get_order_history`, `get_stock_information`, `preview_trade_proposal`) verified **PASS** (HTTP 200, `success: true`) with **financial state unchanged** across all 6 financial tables (`wallets`, `wallet_transactions`, `orders`, `trades`, `holdings`, `payment_transactions`).
- **Browser & Accessibility QA:**
  - Microsoft Edge (`qa/frontend-qa.cjs`): **98/98 PASS**, 0 uncaught exceptions, **0 Axe WCAG 2.1 AA violations**.
  - Opera GX (`qa/frontend-qa.cjs --opera`): **98/98 PASS**, 0 uncaught exceptions.
- **Custom Exception-Handler Security Probes:** **9/9 PASS** (unauthenticated access, cross-user order/conversation isolation, malformed JSON, negative quantities, unknown/SQLi-like symbols, unsupported methods) — zero SQL errors, stack traces, file paths, or credentials leaked.

## Still unverified / blocked

- **Existing real MySQL deployments (BLOCKED):** `db/manual/legacy-wallet-preflight.sql` could not complete locally because no verified backup copy with `wallets` exists on this host (`stock_trading_simulator_verify` lacks `wallets`). Run the preflight against a verified restore and reconcile missing wallets separately before any real deployment.
- **Firefox and WebKit (UNAVAILABLE):** Not installed/blocked on this Windows host.
- **Groq free-tier rate limits:** Back-to-back tool requests triggered `LLM_RATE_LIMIT_ERROR` until spaced; all 6 tools passed when spaced.
- **Jackson 2 compatibility bridge:** `spring-boot-jackson2` is temporary. Plan a separate Jackson 3 migration with API and AI tool regressions.

## Historic record

The 251-test Maven suite and browser screenshots in `qa/FINAL_REVIEW.md` are historic evidence, not current Boot 4.1.3 CI results. PR #2 was merged into `main` earlier; the hardening PR is separate. Do not rewrite or misrepresent those historic snapshots.

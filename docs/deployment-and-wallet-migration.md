# Production readiness and legacy wallet migration
Updated: 2026-12-11. This is a deployment checklist, not a claim of a completed migration.

## Version and build gate

- Candidate Spring Boot version: 4.1.3 (supported 4.x release). Java 21.
- Do not deploy a dependency migration until GitHub Actions **and** a MySQL-backed packaged-JAR smoke test pass.
- Run `mvn -B -ntp clean verify` and `mvn -B -ntp package -DskipTests`, then check login, CSRF, BUY, SELL, top-up, report downloads, and read-only AI.
- Verify the committed packaged assets match the served assets. Never put Groq, database or SMTP secrets in Git.

## Safe existing-schema path

1. Schedule a maintenance window; stop app writes and back up the **entire MySQL schema** (users, wallets, wallet_transactions, orders, trades, holdings, payments, stocks, price history, auth tokens). Verify a restore to a separate database.
2. Run `db/manual/legacy-wallet-preflight.sql` against the restore. Check `SELECT DATABASE()` before every SQL operation. Save the result **privately**.
3. Each legacy user without a wallet must be assessed against orders, trades, holdings and payments. Accounts with history require balance reconstruction from authoritative historical records; there is no safe universal default.
4. **Never create wallets or grant INR 100,000 automatically.** The historical app might have already granted/consumed initial funds. Do not infer balance from a missing wallet.
5. Plan a user-by-user, reviewed, transactional migration in a dedicated patch after obtaining accurate historical starting balances. For each row, preserve user identity; enforce unique `wallets.user_id`, wallet currency `INR`, nonnegative balance, and a matching auditable ledger. Reject ambiguous accounts and abort/roll back.
6. Compare before/after counts and checksums for all financial tables; validate exact balances and `INITIAL_BALANCE` ledger reference uniqueness; confirm a second migration run makes no changes.
7. On a restored clone, run the app with `--spring.profiles.active=prod` so Hibernate uses **validate**, never schema **update**. Resolve validation failures with independently reviewed, versioned migrations.
8. Only after reconciliation, backups, a rehearsed restore and green CI should production deploy proceed. Do not deploy using the `demo` profile or expose database/Groq secrets.
 
## Development versus deployment

- `application.properties` retains `ddl-auto=update` solely for the existing local development workflow. Do not use this profile for live databases.
- `application-prod.properties` uses `ddl-auto=validate`, secure cookies (HTTPS required), and suppressed exception details.
- AI is disabled unless explicitly enabled. All assistant tools are read-only; test financially immutable behavior before deployment.
- Current database migration is **blocked pending verified legacy financial data**. The preflight SQL is read-only intentionally.

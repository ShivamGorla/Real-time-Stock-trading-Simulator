# Current QA status (post-merge Boot 4.1.3 candidate)
Date: 2026-12-11. GitHub Actions workflow: `Java and frontend verification`.

## Verified on the candidate branch

- Java 21, Spring Boot 4.1.3, `mvn -B -ntp clean verify`: **PASS, 252 tests**, 0 failures, 0 errors, 0 skips. Includes new wallet-limit SELL preview regression.
- Spring Boot executable JAR packaged successfully.
- Production and QA JavaScript syntax checks: PASS.
- GitHub Actions MySQL 8.4 **ephemeral** service + executable JAR: PASS registration, CSRF/login, initial wallet, virtual top-up idempotency, BUY/SELL settlement, portfolio, CSV/PDF reports, and logout.
- Reboot the same ephemeral MySQL schema with `--spring.profiles.active=prod` (`ddl-auto=validate`): PASS.
- The pre-documentation-update CI evidence is GitHub Actions run `48745103477`; subsequent documentation-only commits require another current-head run.

## Still unverified / blocked

- **Existing real MySQL deployments:** the test uses a fresh disposable schema, not historical wallets. Run `db/manual/legacy-wallet-preflight.sql` against a verified restore and reconcile missing wallets separately before any real deployment.
- **Live Groq after the dependency upgrade:** earlier live Groq read-only success belongs to the Boot 3.4.1 baseline. Do not claim end-to-end Groq success for this Boot 4.1.3 build until a credential-isolated local retest passes.
- Edge/Opera multi-page browser QA was recorded on earlier commits, not replayed in this GitHub Actions workflow. Firefox and Safari were not validated.
- Jackson 2 is used via deprecated `spring-boot-jackson2` as a migration bridge. Plan a separate Jackson 3 migration with API and AI tool regressions.

## Historic record

The 251-test Maven suite and browser screenshots in `qa/FINAL_REVIEW.md` are historic evidence, not current Boot 4.1.3 CI results. PR #2 was merged into `main` earlier; the hardening PR is separate. Do not rewrite or misrepresent those historic snapshots.

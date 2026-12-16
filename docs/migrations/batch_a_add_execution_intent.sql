-- Batch A Additive Migration: Persist Order Execution Intent
-- Target: stock_trading_simulator (rehearse on disposable/verify clone first)
-- Safe additive DDL: preserves all historical orders, statuses, balances, and timestamps.

-- 1. Preflight check:
-- SELECT DATABASE();
-- SELECT status, COUNT(*) AS row_count FROM orders GROUP BY status;

-- 2. Apply additive column (idempotent check via INFORMATION_SCHEMA recommended):
ALTER TABLE orders
    ADD COLUMN execution_intent VARCHAR(24) NOT NULL DEFAULT 'LEGACY_UNKNOWN';

-- 3. Post-migration verification:
-- SELECT status, execution_intent, COUNT(*) AS row_count FROM orders GROUP BY status, execution_intent;

-- 4. Rollback notes:
-- Prefer retaining the additive column during a compatible application rollback so newly created
-- AUTO_RECOVERABLE / MANUAL intent metadata is not destroyed.
-- If rolling back to a pre-Batch-A application version, note that older OrderService code will not
-- read execution_intent (and would treat any PENDING row as unrecoverable or fail on 409).
-- Only drop the column (ALTER TABLE orders DROP COLUMN execution_intent;) if pre-cutover or
-- if restoring from a verified pre-migration mysqldump backup.

-- Batch B Stage 2 Migration: Add nullable remaining_cost_basis to holdings
-- Target: Disposable verification database (*_verify or stocksim_smoke_test) first.
-- Prerequisite 1: Stop all application instances / writes before running reconstruction.
-- Prerequisite 2: Verified pre-migration mysqldump backup + SHA-256 checksum.
-- Next step: Run docs/migrations/reconstruct_remaining_cost_basis.cjs, then
--            docs/migrations/batch_b_finalize_remaining_cost_basis.sql.
-- Post-migration: Validate resulting schema (--spring.jpa.hibernate.ddl-auto=validate) before restarting application writes.
-- Batch A compatibility: Compatible with orders.execution_intent (Batch A migration).

SET @col_exists := (
  SELECT COUNT(*)
  FROM information_schema.columns
  WHERE table_schema = DATABASE()
    AND table_name = 'holdings'
    AND column_name = 'remaining_cost_basis'
);
SET @add_col_sql := IF(
  @col_exists = 0,
  'ALTER TABLE holdings ADD COLUMN remaining_cost_basis DECIMAL(17,2) NULL',
  'SELECT ''holdings.remaining_cost_basis already exists'' AS info'
);
PREPARE stmt FROM @add_col_sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

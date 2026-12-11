-- Batch B Migration: Add exact remaining_cost_basis to holdings
-- Target: Disposable verification database (*_verify or stocksim_smoke_test) first.
-- Prerequisite 1: Stop all application instances / writes before running reconstruction.
-- Prerequisite 2: Verified pre-migration mysqldump backup + SHA-256 checksum.
-- Post-migration: Validate resulting schema (--spring.jpa.hibernate.ddl-auto=validate) before restarting application writes.
-- Batch A compatibility: Compatible with orders.execution_intent (Batch A migration).

-- Stage 2: Idempotent additive nullable column (do NOT default to 0.00 before historical reconstruction)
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

-- Stage 3 & Stage 4: Run reconstruct_remaining_cost_basis.cjs (fail-closed historical trade reconstruction)
-- before proceeding to Stage 5/6.

-- Stage 5: Reconciliation checks (every count must equal 0 before Stage 6)
SELECT COUNT(*) AS null_cost_basis_count
FROM holdings
WHERE remaining_cost_basis IS NULL;

SELECT COUNT(*) AS closed_nonzero_cost_basis_count
FROM holdings
WHERE quantity = 0 AND remaining_cost_basis <> 0.00;

SELECT COUNT(*) AS negative_cost_basis_count
FROM holdings
WHERE remaining_cost_basis < 0.00;

-- Stage 6: Enforce NOT NULL only after Stage 5 returns all zeros
ALTER TABLE holdings
  MODIFY COLUMN remaining_cost_basis DECIMAL(17,2) NOT NULL;

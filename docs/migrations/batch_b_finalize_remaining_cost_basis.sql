-- Batch B Stage 5-6 Migration: Validate reconstruction and enforce NOT NULL on holdings.remaining_cost_basis
-- Prerequisite: Run batch_b_add_remaining_cost_basis.sql (Stage 2) and reconstruct_remaining_cost_basis.cjs (Stage 3-4) first.
-- Fails closed if any NULL, closed non-zero, or negative remaining_cost_basis row exists.

SET @null_count := (SELECT COUNT(*) FROM holdings WHERE remaining_cost_basis IS NULL);
SET @closed_nonzero := (SELECT COUNT(*) FROM holdings WHERE quantity = 0 AND remaining_cost_basis <> 0.00);
SET @negative_count := (SELECT COUNT(*) FROM holdings WHERE remaining_cost_basis < 0.00);

SELECT @null_count AS null_cost_basis_count,
       @closed_nonzero AS closed_nonzero_cost_basis_count,
       @negative_count AS negative_cost_basis_count;

SET @finalize_sql := IF(
  @null_count = 0 AND @closed_nonzero = 0 AND @negative_count = 0,
  'ALTER TABLE holdings MODIFY COLUMN remaining_cost_basis DECIMAL(17,2) NOT NULL',
  'SELECT * FROM _batch_b_stage5_failed_run_reconstruction_first'
);
PREPARE finalize_stmt FROM @finalize_sql;
EXECUTE finalize_stmt;
DEALLOCATE PREPARE finalize_stmt;

-- Batch F Migration: Add credential_version to users (SEC-001)
-- Target: Disposable verification database (*_verify or stocksim_smoke_test) first.
-- Prerequisite: Verified pre-migration mysqldump backup + SHA-256 checksum.
-- Post-migration: Validate resulting schema (--spring.jpa.hibernate.ddl-auto=validate).

SET @col_exists := (
  SELECT COUNT(*)
  FROM information_schema.columns
  WHERE table_schema = DATABASE()
    AND table_name = 'users'
    AND column_name = 'credential_version'
);
SET @add_col_sql := IF(
  @col_exists = 0,
  'ALTER TABLE users ADD COLUMN credential_version BIGINT NOT NULL DEFAULT 0',
  'SELECT ''users.credential_version already exists'' AS info'
);
PREPARE stmt FROM @add_col_sql;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SELECT COUNT(*) AS invalid_credential_version_count
FROM users
WHERE credential_version IS NULL OR credential_version < 0;

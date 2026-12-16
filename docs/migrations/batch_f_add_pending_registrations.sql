-- Batch F Migration: Add pending_registrations table for two-phase registration (SEC-004)
-- Used when app.auth.email-verification-required=true so mailbox ownership is verified
-- before reserving usernames or creating permanent users/wallets.

CREATE TABLE IF NOT EXISTS pending_registrations (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    email VARCHAR(255) NOT NULL,
    token_hash VARCHAR(64) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    verified_at DATETIME(6) NULL,
    consumed_at DATETIME(6) NULL,
    CONSTRAINT uq_pending_registrations_token_hash UNIQUE (token_hash),
    INDEX idx_pending_reg_email (email),
    INDEX idx_pending_reg_expires (expires_at)
) ENGINE=InnoDB;

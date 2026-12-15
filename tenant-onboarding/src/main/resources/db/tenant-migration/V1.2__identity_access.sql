-- ============================================================
-- V1.2__identity_access.sql
--
-- Identity access additions for tenant schemas:
--   * email verification flag and login-lockout state on tenant_users
--   * single-use password-reset tokens (stored as SHA-256 hex digest only)
--   * single-use email-verification tokens (stored as SHA-256 hex digest only)
--
-- Written with "IF NOT EXISTS" so an already-migrated tenant can re-run it safely.
-- Cross-database DDL only (H2 + PostgreSQL): no vendor-specific types.
-- ============================================================

-- ── tenant-users: email verification + login lockout ────────────────────
-- Mirrors com.holonplatform.multitenant.users.TenantUser
ALTER TABLE tenant_users ADD COLUMN IF NOT EXISTS email_verified BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE tenant_users ADD COLUMN IF NOT EXISTS failed_login_attempts INT NOT NULL DEFAULT 0;
ALTER TABLE tenant_users ADD COLUMN IF NOT EXISTS locked_until TIMESTAMP;

-- ── tenant-signup: password reset tokens ────────────────────────────────
-- Mirrors com.holonplatform.multitenant.signup.password.PasswordResetToken.
-- token_hash stores the SHA-256 hex digest of the raw token, never the raw token.
CREATE TABLE IF NOT EXISTS tenant_password_reset (
    token_hash     VARCHAR(64)   NOT NULL,
    tenant_id      VARCHAR(255)  NOT NULL,
    email          VARCHAR(255)  NOT NULL,
    created_at     TIMESTAMP     NOT NULL,
    expires_at     TIMESTAMP     NOT NULL,
    used_at        TIMESTAMP,
    invalidated_at TIMESTAMP,
    CONSTRAINT pk_tenant_password_reset PRIMARY KEY (token_hash)
);
CREATE INDEX IF NOT EXISTS idx_tenant_password_reset_tenant
    ON tenant_password_reset (tenant_id);
CREATE INDEX IF NOT EXISTS idx_tenant_password_reset_email
    ON tenant_password_reset (tenant_id, email);

-- ── tenant-users: email verification tokens ─────────────────────────────
-- Mirrors com.holonplatform.multitenant.users.EmailVerificationToken.
-- token_hash stores the SHA-256 hex digest of the raw token, never the raw token.
CREATE TABLE IF NOT EXISTS tenant_email_verification (
    token_hash     VARCHAR(64)   NOT NULL,
    tenant_id      VARCHAR(255)  NOT NULL,
    email          VARCHAR(255)  NOT NULL,
    created_at     TIMESTAMP     NOT NULL,
    expires_at     TIMESTAMP     NOT NULL,
    used_at        TIMESTAMP,
    invalidated_at TIMESTAMP,
    CONSTRAINT pk_tenant_email_verification PRIMARY KEY (token_hash)
);
CREATE INDEX IF NOT EXISTS idx_tenant_email_verification_tenant
    ON tenant_email_verification (tenant_id);
CREATE INDEX IF NOT EXISTS idx_tenant_email_verification_email
    ON tenant_email_verification (tenant_id, email);

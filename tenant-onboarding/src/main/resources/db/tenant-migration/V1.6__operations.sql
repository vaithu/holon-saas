-- ============================================================
-- V1.6__operations.sql
--
-- Operations hardening for the framework modules owned by the operations slice:
--   * audit tamper evidence (hash chain columns on audit_entries),
--   * cluster-safe job locking (job_locks — matches JdbcJobLock's own DDL),
--   * atomic quota usage counters (tenant_quota_usage).
--
-- Idempotent and portable across H2 and PostgreSQL:
--   * ALTER TABLE ... ADD COLUMN IF NOT EXISTS (H2 2.x, PostgreSQL 9.6+),
--   * CREATE TABLE / CREATE INDEX IF NOT EXISTS,
--   * only standard types (VARCHAR / BIGINT / TIMESTAMP / TEXT), no vendor types,
--     no sequences, no GENERATED ... IDENTITY, so the same script runs unchanged on
--     both engines.
--
-- Versioned "1.6" (not "2") for the same reason V1.1 is: consuming applications
-- reserve V2__ and above for their own tenant-schema tables.
--
-- These tables are managed by the Holon multi-tenant framework. Consuming
-- applications should number their own scripts V2__ and higher.
-- ============================================================

-- ── tenant-audit: tamper-evident hash chain ─────────────────────────────
-- Mirrors the two nullable columns added to
-- com.holonplatform.multitenant.audit.AuditEntry (previousHash / entryHash).
-- Both are nullable on purpose: rows written before this version have no hash and
-- must stay readable. AuditIntegrityService reports them as unhashed (fail closed)
-- instead of pretending the chain covers them.
ALTER TABLE audit_entries ADD COLUMN IF NOT EXISTS previous_hash VARCHAR(64);
ALTER TABLE audit_entries ADD COLUMN IF NOT EXISTS entry_hash    VARCHAR(64);

-- ── cluster-safe job locking ────────────────────────────────────────────
-- Mirrors com.holonplatform.multitenant.job.JdbcJobLock#DEFAULT_TABLE_NAME and the
-- exact DDL that class issues lazily (CREATE TABLE IF NOT EXISTS job_locks (...)), kept
-- here so a freshly migrated schema already has the table and the first job run does not
-- pay for — or race on — the DDL. Created in every schema because the table is addressed
-- through whatever connection the tenant-aware DataSource hands out.
CREATE TABLE IF NOT EXISTS job_locks (
    lock_name   VARCHAR(255) NOT NULL PRIMARY KEY,
    owner_id    VARCHAR(255) NOT NULL,
    acquired_at TIMESTAMP    NOT NULL,
    expires_at  TIMESTAMP    NOT NULL
);

-- ── tenant-quotas: atomic usage counters ────────────────────────────────
-- One row per (tenant, quota key). This is the cross-instance admission arbiter: a quota
-- reservation is a single conditional UPDATE (used_units + delta <= limit), so two
-- instances cannot both admit the last unit. The counters are periodically reset to the
-- authoritative count derived from the QuotaUsageProviders by QuotaReconciliationJob.
--
-- located in each tenant schema (the table is accessed through the tenant-aware DataSource
-- while the tenant is bound); tenant_id is kept as a column because a single pooled
-- connection can serve several schemas in a shared-schema deployment and because the
-- reconciliation job writes rows per tenant.
CREATE TABLE IF NOT EXISTS tenant_quota_usage (
    tenant_id  VARCHAR(100) NOT NULL,
    quota_key  VARCHAR(100) NOT NULL,
    used_units BIGINT       NOT NULL DEFAULT 0,
    updated_at TIMESTAMP,
    CONSTRAINT pk_tenant_quota_usage PRIMARY KEY (tenant_id, quota_key),
    -- Drift repair needs to enumerate a tenant's counters in one scan.
    CONSTRAINT ck_tenant_quota_usage_non_negative CHECK (used_units >= 0)
);
CREATE INDEX IF NOT EXISTS idx_tenant_quota_usage_tenant ON tenant_quota_usage (tenant_id);

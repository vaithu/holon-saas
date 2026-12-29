-- ============================================================
-- V1.6__operations.sql
--
-- Operations hardening for the framework modules owned by the operations
-- slice: cluster-safe job locking (job_locks - matches JdbcJobLock's own
-- DDL, created here so a freshly migrated schema already has the table and
-- the first job run does not pay for - or race on - the DDL).
--
-- The audit hash-chain columns and the atomic quota counters this script
-- used to add are operator data: they are created once, for every tenant,
-- in the platform schema by
-- db/platform-migration/V2__platform_operator_tables.sql.
--
-- job_locks deliberately stays in the tenant schema as well as in the
-- platform schema: a job bound to a tenant addresses it through that
-- tenant's connection, while the cluster-wide lock uses platform scope.
--
-- Idempotent and portable across H2 and PostgreSQL: CREATE TABLE / CREATE
-- INDEX IF NOT EXISTS, standard types only, no vendor types and no
-- sequences.
--
-- Versioned "1.6" (not "2") for the same reason V1.1 is: consuming
-- applications reserve V2__ and above for their own tenant-schema tables.
-- ============================================================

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

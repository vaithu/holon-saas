-- ============================================================
-- V1__platform_operations.sql
--
-- Framework-owned tables of the PLATFORM schema: the tables the framework itself addresses
-- in platform scope, which no tenant schema can provide.
--
-- Why this file exists
--   The framework's other migrations (db/tenant-migration, applied to every tenant schema
--   during provisioning) create the tenant-scoped tables. Two framework tables are not
--   tenant-scoped: the cluster-wide job lock and the record of when each scheduled job last
--   ran. Both are read and written inside TenantContext.callInPlatformScope(...), so they
--   must exist in the platform schema - a schema-per-tenant deployment has no tenant schema
--   that could hold them, and a shared-schema deployment reads them from the same schema as
--   everything else.
--
-- Ownership
--   These tables are managed by the framework. An application owns the platform "tenant"
--   table (and its element-collection tables) plus any table of its own; it must not create
--   a table with either of these names in the platform schema. FrameworkPlatformTableNames
--   is the compile-time-checkable list, kept in sync with this script by a test in
--   tenant-core.
--
-- job_locks also exists in every tenant schema (V1.6__operations.sql), because a job that
--   runs bound to a tenant addresses it through that tenant's connection. This copy is the
--   one the cluster-wide lock uses in platform scope.
--
-- Portability and idempotency
--   CREATE TABLE IF NOT EXISTS, standard types only (VARCHAR / BIGINT / TIMESTAMP), no
--   sequences and no vendor types, so the same script runs unchanged on H2 and PostgreSQL.
--   Column names mirror the JPA entities exactly, unquoted.
--
-- Versioned "1": an application numbers its own platform-schema scripts V2__ and higher.
-- ============================================================

-- ── cluster-safe scheduled-job exclusion ────────────────────────────────
-- Mirrors com.holonplatform.multitenant.job.JobLockEntity.
CREATE TABLE IF NOT EXISTS job_locks (
    lock_name   VARCHAR(255) NOT NULL PRIMARY KEY,
    owner_id    VARCHAR(255) NOT NULL,
    acquired_at TIMESTAMP    NOT NULL,
    expires_at  TIMESTAMP    NOT NULL
);

-- ── the latest recorded run of every scheduled job ─────────────────────
-- Mirrors com.holonplatform.multitenant.job.JobRunEntity.
CREATE TABLE IF NOT EXISTS tenant_job_run (
    job_name    VARCHAR(255)  NOT NULL PRIMARY KEY,
    started_at  TIMESTAMP     NOT NULL,
    finished_at TIMESTAMP     NOT NULL,
    outcome     VARCHAR(32)   NOT NULL,
    items       BIGINT        NOT NULL,
    detail      VARCHAR(1000),
    runs        BIGINT        NOT NULL,
    failed_runs BIGINT        NOT NULL,
    skips       BIGINT        NOT NULL,
    updated_at  TIMESTAMP     NOT NULL
);

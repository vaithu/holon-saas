-- ============================================================
-- V1.7__audit_chain_head.sql
--
-- Per-tenant chain head for the tamper-evident audit hash chain.
--
-- Why this table exists: the audit hash chain used to be built by reading the newest
-- hashed audit_entries row and inserting the next entry chained to it, with no lock
-- between the read and the insert. Two instances (or two requests on the same instance)
-- writing audit rows for one tenant therefore both read the same predecessor and forked
-- the chain, and the integrity verifier reported the second entry as "tampered". The
-- writer now locks this row (SELECT ... FOR UPDATE) for the whole transaction that
-- inserts an entry and advances last_entry_hash, so writes per tenant are serialised and
-- the chain stays linear across instances.
--
-- One row per tenant, keyed by tenant_id (not a generated id): there is exactly one
-- chain per tenant, and the primary key is what makes the first-writer-wins seed race
-- safe (the loser gets a duplicate-key violation and re-reads the winner's row).
--
-- last_entry_hash holds the entryHash of the newest audit_entries row, or GENESIS when
-- the tenant has no hashed entry yet. It is seeded lazily from the newest existing hashed
-- row on first use, so a tenant whose audit_entries predate the hash chain continues its
-- chain instead of restarting from GENESIS. The row is removed only by a full erasure,
-- where no audit rows remain to chain from.
--
-- Idempotent and portable across H2 and PostgreSQL: CREATE TABLE IF NOT EXISTS, only
-- standard types (VARCHAR / TIMESTAMP), no vendor types or sequences.
--
-- Versioned "1.7" (not "2") for the same reason V1.1 and V1.6 are: consuming applications
-- reserve V2__ and above for their own tenant-schema tables.
-- ============================================================

CREATE TABLE IF NOT EXISTS tenant_audit_chain_head (
    tenant_id       VARCHAR(255) NOT NULL PRIMARY KEY,
    last_entry_hash VARCHAR(64)  NOT NULL,
    updated_at      TIMESTAMP    NOT NULL
);

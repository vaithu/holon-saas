-- ============================================================
-- V1.5__billing_metering.sql
--
-- The one billing table that stays in the tenant schema: the gap-free
-- invoice-number counter.
--
-- Everything else the billing slice owns - subscription, invoices, line
-- items, metered usage, webhook de-duplication, payment profiles, dunning
-- state, receipts, plan upgrades and refunds - is operator data. It is
-- created once, for every tenant, in the platform schema by
-- db/platform-migration/V2__platform_operator_tables.sql, and addressed
-- through the platform schema by the physical naming strategy.
--
-- Why the counter stays here: invoice numbering is per tenant by design
-- ("INV-000042" restarts for every tenant), so the row that produces it
-- belongs to the tenant, and the generator runs on the tenant's own
-- connection inside the transaction that inserts the invoice - which is
-- what keeps the sequence gap-free.
--
-- Applied to every tenant schema by TenantSchemaInitializer alongside the
-- other framework module migrations. Table/column names and types mirror
-- the module's JPA entity exactly (@Table/@Column names, unquoted).
--
-- Every statement is idempotent (CREATE TABLE/INDEX IF NOT EXISTS).
-- Cross-database SQL only: no vendor-specific types.
-- ============================================================

-- ── invoice number sequence ─────────────────────────────────────────────
-- Mirrors com.holonplatform.multitenant.billing.InvoiceNumberSequence.
-- One row per sequence key. The counter is incremented with a
-- compare-and-set update inside the same transaction that inserts the
-- invoice, so a rolled back invoice rolls back its number too: that is what
-- keeps the sequence gap-free. The table lives in the tenant schema, so the
-- shipped generator numbers invoices per tenant.
CREATE TABLE IF NOT EXISTS tenant_billing_invoice_sequence (
    SEQUENCE_KEY  VARCHAR(100)  NOT NULL PRIMARY KEY,
    CURRENT_VALUE BIGINT        NOT NULL,
    UPDATED_AT    TIMESTAMP     NOT NULL
);

-- ============================================================
-- V1.9__billing_refunds.sql
--
-- Recorded refunds: the row that makes a refund visible after the
-- gateway call has returned.
--
-- Applied to every tenant schema by TenantSchemaInitializer alongside
-- the other framework module migrations. Table/column names and types
-- mirror the module's JPA entity exactly (@Table/@Column names,
-- unquoted), so Hibernate's generated SQL and this hand-written DDL
-- fold identifier case identically on H2 and PostgreSQL.
--
-- Every statement is idempotent (CREATE TABLE/INDEX IF NOT EXISTS) so a
-- tenant schema that was already migrated can re-run this script
-- safely. Cross-database SQL only: no vendor-specific types.
--
-- This script only ADDS a table; it never alters an existing one.
-- ============================================================

-- ── payment refunds ─────────────────────────────────────────────────────
-- Mirrors com.holonplatform.multitenant.billing.PaymentRefund.
-- A row is written as REQUESTED before the gateway is called, so a
-- process that stops between the two leaves a record of the intent
-- instead of a silent gap; the gateway's answer then moves it once.
-- PROVIDER_CHARGE_REF is the charge the money comes back from, copied
-- from the receipt - never typed by an operator. STATUS is REQUESTED,
-- SUCCEEDED, FAILED, PENDING or UNKNOWN; everything but FAILED holds
-- its amount against what can still be refunded, because a pending or
-- unknown refund may have moved money.
CREATE TABLE IF NOT EXISTS tenant_billing_payment_refund (
    REFUND_ID           VARCHAR(160)  NOT NULL PRIMARY KEY,
    TENANT_ID           VARCHAR(100)  NOT NULL,
    INVOICE_ID          VARCHAR(100)  NOT NULL,
    SEQUENCE            INT           NOT NULL,
    PROVIDER_CHARGE_REF VARCHAR(255)  NOT NULL,
    PROVIDER_REFUND_REF VARCHAR(255),
    AMOUNT              DECIMAL(12,2) NOT NULL,
    CURRENCY            VARCHAR(3)    NOT NULL,
    STATUS              VARCHAR(50)   NOT NULL,
    REASON              VARCHAR(500),
    FAILURE_CODE        VARCHAR(100),
    MESSAGE             VARCHAR(500),
    IDEMPOTENCY_KEY     VARCHAR(120)  NOT NULL,
    REQUESTED_AT        TIMESTAMP     NOT NULL,
    PROCESSED_AT        TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_tenant_billing_refund_tenant
    ON tenant_billing_payment_refund (TENANT_ID);
CREATE INDEX IF NOT EXISTS idx_tenant_billing_refund_invoice
    ON tenant_billing_payment_refund (INVOICE_ID);
-- One sequence number per invoice: two concurrent refunds cannot both
-- take the same one, so the loser fails instead of writing a second row
-- with the same id.
CREATE UNIQUE INDEX IF NOT EXISTS uq_tenant_billing_refund_sequence
    ON tenant_billing_payment_refund (INVOICE_ID, SEQUENCE);
-- The idempotency key is what turns a retried request into a replay of
-- the same refund rather than a second refund.
CREATE UNIQUE INDEX IF NOT EXISTS uq_tenant_billing_refund_idempotency
    ON tenant_billing_payment_refund (TENANT_ID, IDEMPOTENCY_KEY);

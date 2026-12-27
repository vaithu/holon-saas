-- ============================================================
-- V1.8__billing_receipts_and_upgrades.sql
--
-- The upgrade checkout: a plan change that is bought before it is
-- applied, and the receipt issued when an invoice is settled.
--
-- Applied to every tenant schema by TenantSchemaInitializer alongside
-- the other framework module migrations. Table/column names and types
-- mirror each module's JPA entity exactly (@Table/@Column names,
-- unquoted), so Hibernate's generated SQL and this hand-written DDL
-- fold identifier case identically on H2 and PostgreSQL.
--
-- Every statement is idempotent (CREATE TABLE/INDEX IF NOT EXISTS) so a
-- tenant schema that was already migrated can re-run this script
-- safely. Cross-database SQL only: no vendor-specific types.
--
-- This script only ADDS tables; it never alters an existing one, so an
-- upgrading tenant keeps its invoices, subscriptions and payment
-- profiles.
-- ============================================================

-- ── payment receipts ────────────────────────────────────────────────────
-- Mirrors com.holonplatform.multitenant.billing.PaymentReceipt.
-- RECEIPT_ID is derived from the invoice id ("RCP-" + INVOICE_ID), which
-- is what makes issuing idempotent: a replayed payment confirmation
-- computes the same id and is refused by the primary key instead of
-- writing a second receipt for one payment. The row is never updated -
-- a receipt has no status column because it has no lifecycle.
-- PROVIDER_ID and PROVIDER_CHARGE_REF are nullable: a zero-amount
-- invoice is settled without a charge, and a webhook carries no charge
-- reference. No card data and no payment-method reference is stored.
CREATE TABLE IF NOT EXISTS tenant_billing_payment_receipt (
    RECEIPT_ID         VARCHAR(120)  NOT NULL PRIMARY KEY,
    TENANT_ID          VARCHAR(100)  NOT NULL,
    INVOICE_ID         VARCHAR(100)  NOT NULL,
    AMOUNT             DECIMAL(12,2) NOT NULL,
    CURRENCY           VARCHAR(3)    NOT NULL,
    PAID_AT            TIMESTAMP     NOT NULL,
    ISSUED_AT          TIMESTAMP     NOT NULL,
    PROVIDER_ID        VARCHAR(100),
    PROVIDER_CHARGE_REF VARCHAR(255),
    DESCRIPTION        VARCHAR(500)  NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_tenant_billing_receipt_tenant
    ON tenant_billing_payment_receipt (TENANT_ID);
CREATE INDEX IF NOT EXISTS idx_tenant_billing_receipt_invoice
    ON tenant_billing_payment_receipt (INVOICE_ID);

-- ── pending plan upgrades ───────────────────────────────────────────────
-- Mirrors com.holonplatform.multitenant.billing.PlanUpgrade.
-- One row per upgrade bought through the checkout, keyed by the invoice
-- that pays for it (UPGRADE_ID = INVOICE_ID), so an invoice can carry at
-- most one upgrade and a replayed confirmation finds the same row.
-- The plan itself is NOT changed by this row: it records which change is
-- owed, and the invoice-paid listener applies it after the payment is
-- verified. STATUS is PENDING or APPLIED and moves once, with a
-- compare-and-set update, so two concurrent confirmations cannot both
-- switch the plan.
CREATE TABLE IF NOT EXISTS tenant_billing_plan_upgrade (
    UPGRADE_ID  VARCHAR(100)  NOT NULL PRIMARY KEY,
    TENANT_ID   VARCHAR(100)  NOT NULL,
    FROM_PLAN   VARCHAR(50)   NOT NULL,
    TO_PLAN     VARCHAR(50)   NOT NULL,
    STATUS      VARCHAR(50)   NOT NULL,
    NET_DUE     DECIMAL(12,2) NOT NULL,
    CURRENCY    VARCHAR(3)    NOT NULL,
    CREATED_AT  TIMESTAMP     NOT NULL,
    APPLIED_AT  TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_tenant_billing_upgrade_tenant
    ON tenant_billing_plan_upgrade (TENANT_ID);
-- Supports "does this tenant already have an upgrade waiting to be paid",
-- which the checkout asks before raising a second invoice.
CREATE INDEX IF NOT EXISTS idx_tenant_billing_upgrade_status
    ON tenant_billing_plan_upgrade (TENANT_ID, STATUS);

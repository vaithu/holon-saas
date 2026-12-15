-- ============================================================
-- V1.5__billing_metering.sql
--
-- Billing & monetisation tables added on top of the V1.1 baseline:
-- metered usage, invoice line items, gap-free invoice numbering,
-- inbound webhook dedup, payment profiles and dunning cases.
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
-- V1.1 already creates tenant_billing_invoice and
-- tenant_billing_subscription; this script only ADDS tables and never
-- alters an existing V1/V1.1 table, so an upgrading tenant keeps its
-- invoice and subscription rows.
-- ============================================================

-- ── usage metering ──────────────────────────────────────────────────────
-- Mirrors com.holonplatform.multitenant.billing.UsageRecord.
-- Usage is recorded independently of invoicing so aggregation happens at
-- period end (or via UsageReconciliationJob). IDEMPOTENCY_KEY is optional:
-- the unique index allows many NULLs (rows without a key) in both H2 and
-- PostgreSQL, but rejects a repeated (TENANT_ID, IDEMPOTENCY_KEY) pair, which
-- is what makes ingestion retry-safe without double-counting usage.
CREATE TABLE IF NOT EXISTS tenant_billing_usage_record (
    USAGE_ID        VARCHAR(100)   NOT NULL PRIMARY KEY,
    TENANT_ID       VARCHAR(100)   NOT NULL,
    METRIC          VARCHAR(100)   NOT NULL,
    QUANTITY        DECIMAL(24,6)  NOT NULL,
    OCCURRED_AT     TIMESTAMP      NOT NULL,
    RECORDED_AT     TIMESTAMP      NOT NULL,
    IDEMPOTENCY_KEY VARCHAR(200),
    STATUS          VARCHAR(50)    NOT NULL,
    INVOICE_ID      VARCHAR(100)
);
CREATE INDEX IF NOT EXISTS idx_tenant_billing_usage_tenant
    ON tenant_billing_usage_record (TENANT_ID);
-- Supports the "recorded usage in [from, to) for a tenant" aggregation query
-- without a full scan of the tenant's history.
CREATE INDEX IF NOT EXISTS idx_tenant_billing_usage_period
    ON tenant_billing_usage_record (TENANT_ID, STATUS, OCCURRED_AT);
CREATE UNIQUE INDEX IF NOT EXISTS uq_tenant_billing_usage_idem
    ON tenant_billing_usage_record (TENANT_ID, IDEMPOTENCY_KEY);

-- ── invoice line items ──────────────────────────────────────────────────
-- Mirrors com.holonplatform.multitenant.billing.InvoiceLineItem.
-- Persisted as its own table rather than an @ElementCollection for the reason
-- documented in V1.1: Holon's Datastore projects every bean property in one
-- query, and an empty collection join table silently drops the parent row.
-- AMOUNT is net of tax; TAX_AMOUNT carries the tax applied to this line, so
-- the invoice total can be recomputed as sum(AMOUNT) + sum(TAX_AMOUNT).
CREATE TABLE IF NOT EXISTS tenant_billing_invoice_line_item (
    LINE_ITEM_ID VARCHAR(100)   NOT NULL PRIMARY KEY,
    INVOICE_ID   VARCHAR(100)   NOT NULL,
    TENANT_ID    VARCHAR(100)   NOT NULL,
    LINE_NUMBER  INT            NOT NULL,
    DESCRIPTION  VARCHAR(500)   NOT NULL,
    METRIC       VARCHAR(100),
    QUANTITY     DECIMAL(24,6),
    UNIT_PRICE   DECIMAL(18,6),
    AMOUNT       DECIMAL(12,2)  NOT NULL,
    TAX_AMOUNT   DECIMAL(12,2)  NOT NULL,
    CURRENCY     VARCHAR(3)     NOT NULL,
    CREATED_AT   TIMESTAMP      NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_tenant_billing_line_item_invoice
    ON tenant_billing_invoice_line_item (INVOICE_ID);
CREATE INDEX IF NOT EXISTS idx_tenant_billing_line_item_tenant
    ON tenant_billing_invoice_line_item (TENANT_ID);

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

-- ── inbound payment webhook dedup ───────────────────────────────────────
-- Mirrors com.holonplatform.multitenant.billing.WebhookEventLog.
-- EVENT_LOG_ID is providerId + ":" + eventId. The row is inserted BEFORE the
-- event's side effects are applied, so a replayed delivery hits the unique
-- constraint and is answered as a duplicate without touching invoice or
-- subscription state. OCCURRED_AT lets a late, out-of-order delivery be
-- recorded as IGNORED_STALE instead of reverting newer state.
CREATE TABLE IF NOT EXISTS tenant_billing_webhook_event (
    EVENT_LOG_ID VARCHAR(320)   NOT NULL PRIMARY KEY,
    PROVIDER_ID  VARCHAR(100)   NOT NULL,
    EVENT_ID     VARCHAR(200)   NOT NULL,
    EVENT_TYPE   VARCHAR(50)    NOT NULL,
    TENANT_ID    VARCHAR(100)   NOT NULL,
    RESOURCE_ID  VARCHAR(100),
    OCCURRED_AT  TIMESTAMP      NOT NULL,
    RECEIVED_AT  TIMESTAMP      NOT NULL,
    STATUS       VARCHAR(50)    NOT NULL,
    PROCESSED_AT TIMESTAMP
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_tenant_billing_webhook_event
    ON tenant_billing_webhook_event (PROVIDER_ID, EVENT_ID);
-- Used by the stale-delivery check: latest applied event per tenant/resource.
CREATE INDEX IF NOT EXISTS idx_tenant_billing_webhook_tenant
    ON tenant_billing_webhook_event (TENANT_ID, RESOURCE_ID, OCCURRED_AT);

-- ── payment profiles ────────────────────────────────────────────────────
-- Mirrors com.holonplatform.multitenant.billing.PaymentProfile.
-- Holds opaque provider references only — never card data. PROVIDER_ID is
-- stored alongside the references so a provider switch is detected instead
-- of charging the wrong provider with another provider's reference.
CREATE TABLE IF NOT EXISTS tenant_billing_payment_profile (
    TENANT_ID          VARCHAR(100)  NOT NULL PRIMARY KEY,
    PROVIDER_ID        VARCHAR(100)  NOT NULL,
    CUSTOMER_REF       VARCHAR(255)  NOT NULL,
    PAYMENT_METHOD_REF VARCHAR(255),
    METHOD_TYPE        VARCHAR(50),
    LAST4              VARCHAR(10),
    EXP_MONTH          INT,
    EXP_YEAR           INT,
    UPDATED_AT         TIMESTAMP     NOT NULL
);

-- ── dunning cases ───────────────────────────────────────────────────────
-- Mirrors com.holonplatform.multitenant.billing.DunningRecord.
-- One row per tenant (TENANT_ID is the primary key): the subscription is per
-- tenant, so at most one unpaid-collection process can be in flight for it.
-- NEXT_ACTION_AT is overloaded deliberately — while RETRYING it is the next
-- retry time, while GRACE it equals GRACE_ENDS_AT — which keeps a single
-- non-null timestamp for the compare-and-set state advances.
CREATE TABLE IF NOT EXISTS tenant_billing_dunning (
    TENANT_ID           VARCHAR(100)  NOT NULL PRIMARY KEY,
    INVOICE_ID          VARCHAR(100),
    STATE               VARCHAR(50)   NOT NULL,
    ATTEMPTS            INT           NOT NULL,
    NEXT_ACTION_AT      TIMESTAMP,
    GRACE_ENDS_AT       TIMESTAMP,
    STARTED_AT          TIMESTAMP     NOT NULL,
    UPDATED_AT          TIMESTAMP     NOT NULL,
    SUSPENDED_AT        TIMESTAMP,
    RESOLVED_AT         TIMESTAMP,
    LAST_FAILURE_REASON VARCHAR(255)
);
CREATE INDEX IF NOT EXISTS idx_tenant_billing_dunning_state
    ON tenant_billing_dunning (STATE, NEXT_ACTION_AT);

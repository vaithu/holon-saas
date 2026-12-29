-- ============================================================
-- V1.10__move_operator_tables_to_platform.sql
--
-- Moves this tenant schema's audit, billing and quota rows into the platform
-- schema, then drops the tables here.
--
-- Applied by TenantSchemaInitializer only when
-- holon.tenant.data.operator-tables-in-platform is true, which also requires
-- holon.tenant.data.platform-schema. The platform tables themselves are created
-- at startup by PlatformSchemaInitializer, before any tenant migration runs.
--
-- ${platformSchema} is supplied by the framework as a Flyway placeholder; the
-- name is validated as a safe SQL identifier before it reaches this script.
--
-- Order matters: every copy runs before the first drop. A failure anywhere in the
-- copies leaves the originals intact and the platform tables partly filled; the
-- NOT EXISTS guards make a re-run safe, because a row that already arrived is not
-- inserted twice. Flyway still records a failed migration, so a re-run means
-- repairing the history first (flyway repair, or removing the failed row).
--
-- Columns are listed explicitly everywhere: the platform tables and the tenant
-- tables were written by different scripts and must not be assumed to agree on
-- column order.
--
-- Every row of this schema is copied, not only rows whose tenant_id matches the
-- schema name: nothing is dropped that was not copied, so a stray row cannot be
-- lost.
-- ============================================================

-- ── copy ────────────────────────────────────────────────────────────────

INSERT INTO ${platformSchema}.audit_entries
    (id, tenant_id, action, actor, resource_type, resource_id, description, ip_address, severity, created_at, previous_hash, entry_hash)
SELECT s.id, s.tenant_id, s.action, s.actor, s.resource_type, s.resource_id, s.description, s.ip_address, s.severity, s.created_at, s.previous_hash, s.entry_hash
FROM audit_entries s
WHERE NOT EXISTS (
    SELECT 1 FROM ${platformSchema}.audit_entries p
    WHERE p.tenant_id = s.tenant_id AND p.id = s.id
);

INSERT INTO ${platformSchema}.tenant_audit_chain_head (tenant_id, last_entry_hash, updated_at)
SELECT s.tenant_id, s.last_entry_hash, s.updated_at
FROM tenant_audit_chain_head s
WHERE NOT EXISTS (
    SELECT 1 FROM ${platformSchema}.tenant_audit_chain_head p WHERE p.tenant_id = s.tenant_id
);

INSERT INTO ${platformSchema}.tenant_quota_usage (tenant_id, quota_key, used_units, updated_at)
SELECT s.tenant_id, s.quota_key, s.used_units, s.updated_at
FROM tenant_quota_usage s
WHERE NOT EXISTS (
    SELECT 1 FROM ${platformSchema}.tenant_quota_usage p
    WHERE p.tenant_id = s.tenant_id AND p.quota_key = s.quota_key
);

INSERT INTO ${platformSchema}.tenant_billing_subscription
    (TENANT_ID, PLAN, STATUS, PERIOD_START, PERIOD_END, TRIAL_END, CANCELLED_AT, EXTERNAL_REF)
SELECT s.TENANT_ID, s.PLAN, s.STATUS, s.PERIOD_START, s.PERIOD_END, s.TRIAL_END, s.CANCELLED_AT, s.EXTERNAL_REF
FROM tenant_billing_subscription s
WHERE NOT EXISTS (
    SELECT 1 FROM ${platformSchema}.tenant_billing_subscription p WHERE p.TENANT_ID = s.TENANT_ID
);

INSERT INTO ${platformSchema}.tenant_billing_invoice
    (INVOICE_ID, TENANT_ID, AMOUNT_DUE, CURRENCY, STATUS, ISSUED_AT, PAID_AT, EXTERNAL_REF)
SELECT s.INVOICE_ID, s.TENANT_ID, s.AMOUNT_DUE, s.CURRENCY, s.STATUS, s.ISSUED_AT, s.PAID_AT, s.EXTERNAL_REF
FROM tenant_billing_invoice s
WHERE NOT EXISTS (
    SELECT 1 FROM ${platformSchema}.tenant_billing_invoice p
    WHERE p.TENANT_ID = s.TENANT_ID AND p.INVOICE_ID = s.INVOICE_ID
);

INSERT INTO ${platformSchema}.tenant_billing_invoice_line_item
    (LINE_ITEM_ID, INVOICE_ID, TENANT_ID, LINE_NUMBER, DESCRIPTION, METRIC, QUANTITY, UNIT_PRICE, AMOUNT, TAX_AMOUNT, CURRENCY, CREATED_AT)
SELECT s.LINE_ITEM_ID, s.INVOICE_ID, s.TENANT_ID, s.LINE_NUMBER, s.DESCRIPTION, s.METRIC, s.QUANTITY, s.UNIT_PRICE, s.AMOUNT, s.TAX_AMOUNT, s.CURRENCY, s.CREATED_AT
FROM tenant_billing_invoice_line_item s
WHERE NOT EXISTS (
    SELECT 1 FROM ${platformSchema}.tenant_billing_invoice_line_item p
    WHERE p.TENANT_ID = s.TENANT_ID AND p.LINE_ITEM_ID = s.LINE_ITEM_ID
);

INSERT INTO ${platformSchema}.tenant_billing_usage_record
    (USAGE_ID, TENANT_ID, METRIC, QUANTITY, OCCURRED_AT, RECORDED_AT, IDEMPOTENCY_KEY, STATUS, INVOICE_ID)
SELECT s.USAGE_ID, s.TENANT_ID, s.METRIC, s.QUANTITY, s.OCCURRED_AT, s.RECORDED_AT, s.IDEMPOTENCY_KEY, s.STATUS, s.INVOICE_ID
FROM tenant_billing_usage_record s
WHERE NOT EXISTS (
    SELECT 1 FROM ${platformSchema}.tenant_billing_usage_record p
    WHERE p.TENANT_ID = s.TENANT_ID AND p.USAGE_ID = s.USAGE_ID
);

INSERT INTO ${platformSchema}.tenant_billing_webhook_event
    (EVENT_LOG_ID, PROVIDER_ID, EVENT_ID, EVENT_TYPE, TENANT_ID, RESOURCE_ID, OCCURRED_AT, RECEIVED_AT, STATUS, PROCESSED_AT)
SELECT s.EVENT_LOG_ID, s.PROVIDER_ID, s.EVENT_ID, s.EVENT_TYPE, s.TENANT_ID, s.RESOURCE_ID, s.OCCURRED_AT, s.RECEIVED_AT, s.STATUS, s.PROCESSED_AT
FROM tenant_billing_webhook_event s
WHERE NOT EXISTS (
    SELECT 1 FROM ${platformSchema}.tenant_billing_webhook_event p
    WHERE p.TENANT_ID = s.TENANT_ID AND p.EVENT_LOG_ID = s.EVENT_LOG_ID
);

INSERT INTO ${platformSchema}.tenant_billing_payment_profile
    (TENANT_ID, PROVIDER_ID, CUSTOMER_REF, PAYMENT_METHOD_REF, METHOD_TYPE, LAST4, EXP_MONTH, EXP_YEAR, UPDATED_AT)
SELECT s.TENANT_ID, s.PROVIDER_ID, s.CUSTOMER_REF, s.PAYMENT_METHOD_REF, s.METHOD_TYPE, s.LAST4, s.EXP_MONTH, s.EXP_YEAR, s.UPDATED_AT
FROM tenant_billing_payment_profile s
WHERE NOT EXISTS (
    SELECT 1 FROM ${platformSchema}.tenant_billing_payment_profile p WHERE p.TENANT_ID = s.TENANT_ID
);

INSERT INTO ${platformSchema}.tenant_billing_dunning
    (TENANT_ID, INVOICE_ID, STATE, ATTEMPTS, NEXT_ACTION_AT, GRACE_ENDS_AT, STARTED_AT, UPDATED_AT, SUSPENDED_AT, RESOLVED_AT, LAST_FAILURE_REASON)
SELECT s.TENANT_ID, s.INVOICE_ID, s.STATE, s.ATTEMPTS, s.NEXT_ACTION_AT, s.GRACE_ENDS_AT, s.STARTED_AT, s.UPDATED_AT, s.SUSPENDED_AT, s.RESOLVED_AT, s.LAST_FAILURE_REASON
FROM tenant_billing_dunning s
WHERE NOT EXISTS (
    SELECT 1 FROM ${platformSchema}.tenant_billing_dunning p WHERE p.TENANT_ID = s.TENANT_ID
);

INSERT INTO ${platformSchema}.tenant_billing_payment_receipt
    (RECEIPT_ID, TENANT_ID, INVOICE_ID, AMOUNT, CURRENCY, PAID_AT, ISSUED_AT, PROVIDER_ID, PROVIDER_CHARGE_REF, DESCRIPTION)
SELECT s.RECEIPT_ID, s.TENANT_ID, s.INVOICE_ID, s.AMOUNT, s.CURRENCY, s.PAID_AT, s.ISSUED_AT, s.PROVIDER_ID, s.PROVIDER_CHARGE_REF, s.DESCRIPTION
FROM tenant_billing_payment_receipt s
WHERE NOT EXISTS (
    SELECT 1 FROM ${platformSchema}.tenant_billing_payment_receipt p
    WHERE p.TENANT_ID = s.TENANT_ID AND p.RECEIPT_ID = s.RECEIPT_ID
);

INSERT INTO ${platformSchema}.tenant_billing_plan_upgrade
    (UPGRADE_ID, TENANT_ID, FROM_PLAN, TO_PLAN, STATUS, NET_DUE, CURRENCY, CREATED_AT, APPLIED_AT)
SELECT s.UPGRADE_ID, s.TENANT_ID, s.FROM_PLAN, s.TO_PLAN, s.STATUS, s.NET_DUE, s.CURRENCY, s.CREATED_AT, s.APPLIED_AT
FROM tenant_billing_plan_upgrade s
WHERE NOT EXISTS (
    SELECT 1 FROM ${platformSchema}.tenant_billing_plan_upgrade p
    WHERE p.TENANT_ID = s.TENANT_ID AND p.UPGRADE_ID = s.UPGRADE_ID
);

INSERT INTO ${platformSchema}.tenant_billing_payment_refund
    (REFUND_ID, TENANT_ID, INVOICE_ID, SEQUENCE, PROVIDER_CHARGE_REF, PROVIDER_REFUND_REF, AMOUNT, CURRENCY, STATUS, REASON, FAILURE_CODE, MESSAGE, IDEMPOTENCY_KEY, REQUESTED_AT, PROCESSED_AT)
SELECT s.REFUND_ID, s.TENANT_ID, s.INVOICE_ID, s.SEQUENCE, s.PROVIDER_CHARGE_REF, s.PROVIDER_REFUND_REF, s.AMOUNT, s.CURRENCY, s.STATUS, s.REASON, s.FAILURE_CODE, s.MESSAGE, s.IDEMPOTENCY_KEY, s.REQUESTED_AT, s.PROCESSED_AT
FROM tenant_billing_payment_refund s
WHERE NOT EXISTS (
    SELECT 1 FROM ${platformSchema}.tenant_billing_payment_refund p
    WHERE p.TENANT_ID = s.TENANT_ID AND p.REFUND_ID = s.REFUND_ID
);

-- ── drop ────────────────────────────────────────────────────────────────
-- Only after every copy above has succeeded. The numbering counter
-- (tenant_billing_invoice_sequence) and job_locks stay: the counter is per tenant
-- by design, and a job_locks copy in a tenant schema is harmless.

DROP TABLE IF EXISTS audit_entries;
DROP TABLE IF EXISTS tenant_audit_chain_head;
DROP TABLE IF EXISTS tenant_quota_usage;
DROP TABLE IF EXISTS tenant_billing_subscription;
DROP TABLE IF EXISTS tenant_billing_invoice_line_item;
DROP TABLE IF EXISTS tenant_billing_invoice;
DROP TABLE IF EXISTS tenant_billing_usage_record;
DROP TABLE IF EXISTS tenant_billing_webhook_event;
DROP TABLE IF EXISTS tenant_billing_payment_profile;
DROP TABLE IF EXISTS tenant_billing_dunning;
DROP TABLE IF EXISTS tenant_billing_payment_receipt;
DROP TABLE IF EXISTS tenant_billing_plan_upgrade;
DROP TABLE IF EXISTS tenant_billing_payment_refund;

package com.holonplatform.multitenant;

import java.util.Set;

/**
 * The exact set of table names the framework creates in the <em>platform</em> schema, through its
 * own Flyway scripts on the {@code db/platform-migration/} classpath location.
 *
 * <h2>Platform schema and tenant schema</h2>
 * <p>The framework's tenant-scoped tables are created in every tenant schema by the scripts in
 * {@code db/tenant-migration/} and are listed in {@link FrameworkReservedTableNames}. The tables
 * here are the other half: the ones the framework addresses in platform scope, which no tenant
 * schema can provide — the cluster-wide job lock and job-run record, plus the operator tables
 * (audit, billing, quota) that hold every tenant's rows in one place. An application owns the
 * platform {@code tenant} table (and its element-collection tables) and every table of its own; it
 * must not create a table with one of these names in the platform schema.
 *
 * <h2>Usage</h2>
 * <pre>{@code
 * @Test
 * void myPlatformTablesDoNotCollideWithFrameworkTables() {
 *     Set<String> myTables = Set.of("crm_account", "operator_account");
 *     assertThat(myTables).doesNotContainAnyElementsOf(FrameworkPlatformTableNames.ALL);
 * }
 * }</pre>
 *
 * <p><strong>Keeping this list in sync:</strong> {@code tenant-core} has a test
 * ({@code FrameworkPlatformTableNamesSyncTest}) that parses the actual platform migration scripts
 * and asserts the table names found there exactly match {@link #ALL}. A script that adds, renames
 * or removes a table fails that test until this list is updated.
 */
public final class FrameworkPlatformTableNames {

	private FrameworkPlatformTableNames() {
	}

	/** Cluster-wide scheduled-job exclusion ({@code JobLockEntity}). Also created in every tenant schema. */
	public static final Set<String> JOB_LOCKS = Set.of("job_locks");

	/** The latest recorded run of every scheduled job ({@code JobRunEntity}). */
	public static final Set<String> JOB_RUNS = Set.of("tenant_job_run");

	/** The audit trail and its per-tenant hash-chain head. */
	public static final Set<String> AUDIT_TABLES = Set.of(
			"audit_entries",
			"tenant_audit_chain_head");

	/** The multi-instance-safe quota usage ledger. */
	public static final Set<String> QUOTA_TABLES = Set.of("tenant_quota_usage");

	/**
	 * The billing ledger: subscription, invoices, line items, usage, webhook de-duplication,
	 * payment profile, dunning state, receipts, plan upgrades and refunds.
	 *
	 * <p>The gap-free invoice counter ({@code tenant_billing_invoice_sequence}) is deliberately
	 * absent: numbering is per tenant, so that table stays in the tenant schema.
	 */
	public static final Set<String> BILLING_TABLES = Set.of(
			"tenant_billing_subscription",
			"tenant_billing_invoice",
			"tenant_billing_invoice_line_item",
			"tenant_billing_usage_record",
			"tenant_billing_webhook_event",
			"tenant_billing_payment_profile",
			"tenant_billing_dunning",
			"tenant_billing_payment_receipt",
			"tenant_billing_plan_upgrade",
			"tenant_billing_payment_refund");

	/**
	 * The operator tables: every table whose rows belong to a tenant but which is held once, for
	 * all tenants, in the platform schema.
	 */
	public static final Set<String> OPERATOR_TABLES = java.util.stream.Stream
			.of(AUDIT_TABLES, QUOTA_TABLES, BILLING_TABLES)
			.flatMap(Set::stream)
			.collect(java.util.stream.Collectors.toUnmodifiableSet());

	/** Every table this framework creates in the platform schema. */
	public static final Set<String> ALL = java.util.stream.Stream
			.of(JOB_LOCKS, JOB_RUNS, OPERATOR_TABLES)
			.flatMap(Set::stream)
			.collect(java.util.stream.Collectors.toUnmodifiableSet());
}
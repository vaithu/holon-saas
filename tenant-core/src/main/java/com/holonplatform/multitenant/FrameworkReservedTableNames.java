package com.holonplatform.multitenant;

import java.util.Set;

/**
 * The exact set of table names created inside every tenant schema by the {@code holon-saas}
 * framework's own Flyway migration scripts (in {@code tenant-onboarding}'s
 * {@code db/tenant-migration/} classpath location, applied automatically during tenant
 * provisioning).
 *
 * <h2>Why this exists</h2>
 * <p>Every consuming application adds its own {@code V2__}-and-higher Flyway scripts to the same
 * tenant schema, alongside the framework's {@code V1__}/{@code V1.1__} scripts. Picking an
 * application table name that collides with one of these reserved names causes a Flyway
 * migration failure (or worse, silent data corruption if checksums/validation are disabled) —
 * and, until now, discovering the exact reserved list meant reading the actual {@code .sql}
 * files or the (Markdown, therefore not mechanically checkable) new-app checklist. This class
 * makes the list a compile-time-checkable Java constant instead.
 *
 * <h2>What is deliberately not here</h2>
 * <p>Audit, billing and quota are operator data: those tables are created once, for every tenant,
 * in the platform schema and are listed in {@link FrameworkPlatformTableNames}. They are not
 * reserved names in a tenant schema, because they no longer exist in one. Under
 * {@code DATABASE_PER_TENANT} the framework adds {@code db/tenant-operator-tables} to the tenant
 * locations, which creates them inside each tenant database instead.
 *
 * <h2>Usage</h2>
 * <p>In a new application's own test suite:
 * <pre>{@code
 * @Test
 * void myAppTablesDoNotCollideWithFrameworkTables() {
 *     Set<String> myTables = Set.of("crm_account", "crm_contact", "crm_opportunity");
 *     assertThat(myTables).doesNotContainAnyElementsOf(FrameworkReservedTableNames.ALL);
 * }
 * }</pre>
 *
 * <p><strong>Keeping this list in sync:</strong> {@code tenant-onboarding} has a test
 * ({@code FrameworkReservedTableNamesSyncTest}) that parses the actual {@code V1__}/{@code V1.1__}
 * migration scripts and asserts the table names found there exactly match this constant. If a
 * future migration script adds, renames, or removes a table, that test will fail until this list
 * is updated to match — this list can never legitimately drift out of sync with the SQL that
 * actually runs.
 */
public final class FrameworkReservedTableNames {

	private FrameworkReservedTableNames() {
	}

	/**
	 * Tables created by {@code V1__tenant_baseline.sql}.
	 *
	 * <p>Note: as of this writing, none of these three tables is backed by any JPA entity or
	 * Holon Datastore mapping anywhere in the framework — they are reserved schema real estate
	 * for future framework features, not currently read or written by any framework code path.
	 * They are still reserved (not safe to reuse) because they physically exist in every
	 * provisioned tenant schema today.
	 */
	public static final Set<String> BASELINE = Set.of(
			"tenant_settings",
			"tenant_feature_flags",
			"tenant_audit_log");

	/**
	 * Tables created by {@code V1.1__tenant_framework_module_tables.sql}, backing the optional
	 * framework modules (tenant-users, tenant-invitations, tenant-whatsapp-messaging,
	 * tenant-permissions, tenant-settings).
	 */
	public static final Set<String> MODULE_TABLES = Set.of(
			"tenant_users",
			"user_invitation",
			"whatsapp_conversation",
			"whatsapp_message",
			"tenant_permissions",
			"tenant_permission_overrides",
			"tenant_custom_roles",
			"tenant_setting_override",
			"tenant_plan_setting_default");

	/**
	 * Tables created by {@code V1.2__identity_access.sql} (password reset and email-verification
	 * tokens, login-lockout columns on {@code tenant_users}) and
	 * {@code V1.3__api_keys_and_sessions.sql} (API keys, sessions, MFA enrolment/backup
	 * codes/settings, per-tenant identity-provider configuration).
	 */
	public static final Set<String> IDENTITY_TABLES = Set.of(
			"tenant_password_reset",
			"tenant_email_verification",
			"tenant_api_keys",
			"tenant_sessions",
			"tenant_mfa_enrollments",
			"tenant_mfa_backup_codes",
			"tenant_mfa_settings",
			"tenant_identity_providers");

	/**
	 * Tables created by {@code V1.4__tenant_lifecycle.sql} — the per-tenant lifecycle history.
	 * The platform-side offboarding state deliberately lives on the tenant row's attributes
	 * instead, because it has to outlive the tenant schema being dropped.
	 */
	public static final Set<String> LIFECYCLE_TABLES = Set.of(
			"tenant_lifecycle_event");

	/**
	 * The one billing table created by {@code V1.5__billing_metering.sql} — the gap-free
	 * invoice-number sequence, which is per tenant by design and therefore stays in the tenant
	 * schema while the rest of the billing ledger lives in the platform schema.
	 */
	public static final Set<String> BILLING_TABLES = Set.of(
			"tenant_billing_invoice_sequence");

	/**
	 * Tables created by {@code V1.6__operations.sql} — the cluster-wide job lock, addressed
	 * through whatever connection the tenant-aware DataSource hands out, so it exists in every
	 * schema. The quota usage ledger that used to be created here is operator data and now lives
	 * in the platform schema.
	 */
	public static final Set<String> OPERATIONS_TABLES = Set.of(
			"job_locks");

	/**
	 * The complete set of reserved tenant-schema table names — the union of {@link #BASELINE},
	 * {@link #MODULE_TABLES}, {@link #IDENTITY_TABLES}, {@link #LIFECYCLE_TABLES},
	 * {@link #BILLING_TABLES} and {@link #OPERATIONS_TABLES}. This is the set a new application
	 * should check its own table names against.
	 */
	public static final Set<String> ALL = java.util.stream.Stream
			.of(BASELINE, MODULE_TABLES, IDENTITY_TABLES, LIFECYCLE_TABLES, BILLING_TABLES,
					OPERATIONS_TABLES)
			.flatMap(Set::stream)
			.collect(java.util.stream.Collectors.toUnmodifiableSet());
}
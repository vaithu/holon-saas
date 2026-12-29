package com.holonplatform.multitenant.lifecycle;

import com.holonplatform.multitenant.FrameworkReservedTableNames;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The framework's own tenant-data tables, declared next to the reserved-name inventory they are
 * derived from.
 *
 * <h2>Why this list is not read from the migration scripts at runtime</h2>
 * <p>{@link FrameworkReservedTableNames} already enumerates every table the framework's Flyway
 * scripts create in a tenant schema, and {@code tenant-onboarding}'s
 * {@code FrameworkReservedTableNamesSyncTest} fails if that constant drifts from the SQL. This
 * class adds the second fact a row-level erasure needs — whether a table carries a tenant column —
 * and is guarded by the same kind of test, so a new framework table cannot be added without
 * deciding how it is erased.
 *
 * <h2>Two locations</h2>
 * <p>{@link #ALL} are the tables that live in every tenant schema. {@link #PLATFORM} are the
 * operator tables — audit, billing and quota — which hold every tenant's rows once, in the
 * platform schema. Both hold tenant data and both are erased and exported per tenant, but only
 * {@link #ALL} disappears when a tenant schema is dropped, which is exactly why the operator
 * tables must be reached through the platform connection instead.
 *
 * <h2>Tables deliberately absent</h2>
 * <p>{@link #EXCLUDED} lists reserved tables that exist in every tenant schema but hold no single
 * tenant's data. They must never be erased or exported per tenant: doing so would delete
 * cluster-wide or plan-level state. An application that repurposes one of them for tenant data
 * must contribute its own {@link TenantTableRegistry} and its own erasure path.
 */
public final class FrameworkTenantTables {

	private FrameworkTenantTables() {
	}

	/**
	 * Every framework table that lives in a tenant schema and whose rows belong to a tenant, in a
	 * stable order.
	 *
	 * <p>All but one are tenant-discriminated ({@code tenant_id}).
	 * {@code tenant_billing_invoice_sequence} has no tenant column — it is a per-tenant invoice
	 * counter scoped by schema — so it can only be erased or exported through a connection that
	 * is already scoped to one tenant.
	 */
	public static final List<TenantTableDescriptor> ALL = List.of(
			TenantTableDescriptor.of("tenant_users", "tenant_id", "tenant-users"),
			TenantTableDescriptor.of("user_invitation", "tenant_id", "tenant-invitations"),
			TenantTableDescriptor.of("whatsapp_conversation", "tenant_id", "tenant-whatsapp"),
			TenantTableDescriptor.of("whatsapp_message", "tenant_id", "tenant-whatsapp"),
			TenantTableDescriptor.of("tenant_permissions", "tenant_id", "tenant-permissions"),
			TenantTableDescriptor.of("tenant_permission_overrides", "tenant_id", "tenant-permissions"),
			TenantTableDescriptor.of("tenant_custom_roles", "tenant_id", "tenant-permissions"),
			TenantTableDescriptor.of("tenant_setting_override", "tenant_id", "tenant-settings"),
			TenantTableDescriptor.of("tenant_password_reset", "tenant_id", "tenant-security"),
			TenantTableDescriptor.of("tenant_email_verification", "tenant_id", "tenant-security"),
			TenantTableDescriptor.of("tenant_api_keys", "tenant_id", "tenant-security"),
			TenantTableDescriptor.of("tenant_sessions", "tenant_id", "tenant-security"),
			TenantTableDescriptor.of("tenant_mfa_enrollments", "tenant_id", "tenant-security"),
			TenantTableDescriptor.of("tenant_mfa_backup_codes", "tenant_id", "tenant-security"),
			TenantTableDescriptor.of("tenant_mfa_settings", "tenant_id", "tenant-security"),
			TenantTableDescriptor.of("tenant_identity_providers", "tenant_id", "tenant-security"),
			TenantTableDescriptor.schemaScoped("tenant_billing_invoice_sequence", "tenant-billing"),
			TenantTableDescriptor.of("tenant_lifecycle_event", "tenant_id", "tenant-onboarding"));

	/**
	 * The operator tables: every tenant's audit, billing and quota rows, held once in the platform
	 * schema. Erasure and export reach them through the platform connection with a tenant
	 * predicate, because dropping the tenant schema does not touch them.
	 */
	public static final List<TenantTableDescriptor> PLATFORM = List.of(
			TenantTableDescriptor.platform("audit_entries", "tenant_id", "tenant-audit"),
			TenantTableDescriptor.platform("tenant_audit_chain_head", "tenant_id", "tenant-audit"),
			TenantTableDescriptor.platform("tenant_quota_usage", "tenant_id", "tenant-quotas"),
			TenantTableDescriptor.platform("tenant_billing_subscription", "tenant_id", "tenant-billing"),
			TenantTableDescriptor.platform("tenant_billing_invoice", "tenant_id", "tenant-billing"),
			TenantTableDescriptor.platform("tenant_billing_invoice_line_item", "tenant_id", "tenant-billing"),
			TenantTableDescriptor.platform("tenant_billing_usage_record", "tenant_id", "tenant-billing"),
			TenantTableDescriptor.platform("tenant_billing_webhook_event", "tenant_id", "tenant-billing"),
			TenantTableDescriptor.platform("tenant_billing_payment_profile", "tenant_id", "tenant-billing"),
			TenantTableDescriptor.platform("tenant_billing_dunning", "tenant_id", "tenant-billing"),
			TenantTableDescriptor.platform("tenant_billing_payment_receipt", "tenant_id", "tenant-billing"),
			TenantTableDescriptor.platform("tenant_billing_plan_upgrade", "tenant_id", "tenant-billing"),
			TenantTableDescriptor.platform("tenant_billing_payment_refund", "tenant_id", "tenant-billing"));

	/**
	 * Reserved tables that hold no single tenant's data, with the reason each is excluded.
	 *
	 * <p>Keyed by table name so a drift test can assert that every reserved table is either
	 * declared in {@link #ALL} or excluded here — never silently forgotten.
	 */
	public static final Map<String, String> EXCLUDED;

	static {
		Map<String, String> excluded = new LinkedHashMap<>();
		excluded.put("job_locks",
				"cluster-wide job lock rows addressed through whatever connection is handed out; "
						+ "they belong to no tenant and deleting them would break locking");
		excluded.put("tenant_plan_setting_default",
				"plan-level defaults, not tenant data");
		excluded.put("tenant_settings",
				"V1 baseline reserved table with no framework entity and no tenant column");
		excluded.put("tenant_feature_flags",
				"V1 baseline reserved table with no framework entity and no tenant column");
		excluded.put("tenant_audit_log",
				"V1 baseline reserved table with no framework entity and no tenant column");
		EXCLUDED = Map.copyOf(excluded);
	}

	/** A registry contributing the framework's own tenant-data tables, in both locations. */
	public static TenantTableRegistry registry() {
		return () -> java.util.stream.Stream.concat(ALL.stream(), PLATFORM.stream()).toList();
	}
}
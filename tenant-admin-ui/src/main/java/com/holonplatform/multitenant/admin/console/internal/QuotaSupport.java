package com.holonplatform.multitenant.admin.console.internal;

import java.util.List;

import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.admin.console.QuotaLimitSummary;
import com.holonplatform.multitenant.admin.console.QuotaSummary;

/**
 * The quota side of the console, behind a port that mentions no quota type.
 *
 * <p>Quotas are an optional dependency, so {@link DefaultTenantConsoleService} must not name a quota
 * class: a class that references a missing type fails to verify the moment the JVM loads the method
 * that uses it. The implementation is created by {@link TenantConsoleQuotaAutoConfiguration}, which
 * only exists when the quota module is on the classpath.
 *
 * <p>Implementations are called with the tenant bound to the tenant context and no platform scope
 * active: a quota is evaluated against the bound tenant's plan, and a usage provider may read the
 * tenant's own schema.
 */
interface QuotaSupport {

	/** Whether the console can read a tenant's quotas at all. */
	boolean available();

	/**
	 * Every quota registered for the tenant, in key order.
	 *
	 * <p>A quota the platform cannot evaluate is reported as such rather than left out: an
	 * operator has to see the quota that is misconfigured next to the ones that are fine.
	 */
	List<QuotaSummary> quotas(String tenantId);

	/**
	 * The limit every registered quota sets for {@code plan}, in key order - what a plan change
	 * would switch the tenant to, read from the definitions themselves.
	 *
	 * <p>Additive default method: a console whose quota module cannot answer returns nothing
	 * rather than failing to compile against an older implementation.
	 */
	default List<QuotaLimitSummary> limits(TenantPlan plan) {
		return List.of();
	}
}

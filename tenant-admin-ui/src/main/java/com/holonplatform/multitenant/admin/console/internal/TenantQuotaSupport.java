package com.holonplatform.multitenant.admin.console.internal;

import java.util.Comparator;
import java.util.List;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.admin.console.QuotaLimitSummary;
import com.holonplatform.multitenant.admin.console.QuotaSummary;
import com.holonplatform.multitenant.permissions.SystemPermissionContext;
import com.holonplatform.multitenant.quotas.QuotaCheckResult;
import com.holonplatform.multitenant.quotas.QuotaDefinition;
import com.holonplatform.multitenant.quotas.TenantQuotaService;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The adapter between the quota module and the console's own records.
 *
 * <h2>Why the checks run as a system call</h2>
 * <p>A usage provider may read the tenant's own data through a service that is guarded in the
 * tenant's context - the platform's own {@code max_users} provider counts through
 * {@code TenantUserService.count}, which carries
 * {@code @RequiresPermission({"USER_VIEW", "ADMIN"})}. An operator has no tenant-bound
 * permissions: they act on the control plane, so such a read would always be denied and the quota
 * would come back unreadable. The console has already authorized the operator through its own
 * authorizer, and enters {@link SystemPermissionContext} for the check - the platform's sanctioned
 * way to run a permission-guarded call on behalf of an authorized system caller.
 *
 * <p>Two things it deliberately does not do. It does not call
 * {@code TenantQuotaService.getAllQuotas}: that answers every definition in one call and fails as a
 * whole when a single definition has no limit for the tenant's plan, which would turn one
 * misconfigured quota into an empty screen. And it does not let a failed check escape: a quota the
 * platform refuses to evaluate is a row that says so.
 */
final class TenantQuotaSupport implements QuotaSupport {

	private static final Logger log = LoggerFactory.getLogger(TenantQuotaSupport.class);

	private final TenantQuotaService service;

	TenantQuotaSupport(TenantQuotaService service) {
		this.service = service;
	}

	@Override
	public boolean available() {
		return service != null;
	}

	@Override
	public List<QuotaSummary> quotas(String tenantId) {
		if (service == null) {
			return List.of();
		}
		// The declared order is the quota key: the platform keeps its definitions in a map, so
		// without this the rows would come back in whatever order the map happens to iterate.
		return service.listDefinitions().stream()
				.sorted(Comparator.comparing(definition -> definition.key().key()))
				.map(definition -> read(tenantId, definition))
				.toList();
	}

	@Override
	public List<QuotaLimitSummary> limits(TenantPlan plan) {
		if (service == null || plan == null) {
			return List.of();
		}
		// Read from the definitions, not from a quota check: this is what the plan says, before any
		// tenant is switched to it, so no usage and no tenant-bound permission is involved.
		return service.listDefinitions().stream()
				.sorted(Comparator.comparing(definition -> definition.key().key()))
				.map(definition -> definition.hasLimit(plan)
						? QuotaLimitSummary.of(definition.key().key(), definition.key().description(),
								definition.getLimit(plan))
						: QuotaLimitSummary.notConfigured(definition.key().key(), definition.key().description()))
				.toList();
	}

	private QuotaSummary read(String tenantId, QuotaDefinition definition) {
		String key = definition.key().key();
		String description = definition.key().description();
		TenantPlan plan = TenantContext.get().map(TenantDetails::getPlan).orElse(null);
		if (plan != null && !definition.hasLimit(plan)) {
			// Reported from the definition itself, so the row says the same thing whether the
			// application's enforcement policy refuses such a quota or treats it as unlimited.
			return QuotaSummary.notConfigured(key, description, plan.name());
		}
		try {
			QuotaCheckResult result = SystemPermissionContext
					.callAsSystem(() -> service.checkQuota(tenantId, definition.key()));
			return QuotaSummary.of(key, description, result.currentUsage(), result.limit(), result.unlimited(),
					result.exceeded());
		} catch (RuntimeException e) {
			// The cause is logged, not just its message: an unreadable quota is usually the
			// application's own provider failing, and the operator who has to fix it needs the
			// stack, not a one-line summary.
			log.debug("Quota '{}' could not be evaluated for tenant '{}'", key, tenantId, e);
			return QuotaSummary.unreadable(key, description, message(e));
		}
	}

	private static String message(RuntimeException e) {
		return e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage();
	}
}

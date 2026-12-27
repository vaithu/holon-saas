package com.holonplatform.multitenant.admin.console.internal;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import com.holonplatform.multitenant.admin.console.DunningSummary;
import com.holonplatform.multitenant.billing.dunning.DunningService;
import com.holonplatform.multitenant.permissions.SystemPermissionContext;

/**
 * Billing-module-backed {@link DunningSupport}.
 *
 * <h2>Why advancing a case runs as a system call</h2>
 * <p>{@code processDueForTenant} carries {@code @RequiresPermission({"BILLING_MANAGE", "ADMIN"})},
 * which is answered from the tenant's own permission set, and it can suspend a tenant whose grace
 * period has run out. An operator has no tenant-bound permissions; the console has authorized the
 * operator itself and enters {@link SystemPermissionContext} for this one call. Reading a case
 * carries no guard and is called directly.
 *
 * <h2>Nothing is forced</h2>
 * <p>The platform's own schedule decides what is due: a retry that has not come due yet, and a
 * grace period that has not run out, are both left alone. The console reports "nothing was due"
 * rather than pretending it retried something.
 */
class BillingDunningSupport implements DunningSupport {

	private final DunningService dunningService;

	BillingDunningSupport(DunningService dunningService) {
		this.dunningService = dunningService;
	}

	@Override
	public boolean available() {
		return dunningService != null;
	}

	@Override
	public Optional<DunningSummary> dunning(String tenantId) {
		return dunningService.findByTenant(tenantId).map(BillingSummaries::dunning);
	}

	@Override
	public List<DunningSummary> processDue(String tenantId) {
		return SystemPermissionContext.callAsSystem(() -> dunningService.processDueForTenant(tenantId, Instant.now()))
				.stream().map(BillingSummaries::dunning).toList();
	}
}

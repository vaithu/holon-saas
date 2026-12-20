package com.holonplatform.multitenant.admin.console.internal;

import java.util.Optional;

import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.admin.console.PlanChangeOutcome;
import com.holonplatform.multitenant.admin.console.PlanChangePreview;
import com.holonplatform.multitenant.admin.console.SubscriptionSummary;

/**
 * The billing side of the console, behind a port that mentions no billing type.
 *
 * <p>Billing is an optional dependency, so {@link DefaultTenantConsoleService} must not name a
 * billing class: a class that references a missing type fails to verify the moment the JVM loads
 * the method that uses it. The billing implementation of this port is created by its own
 * auto-configuration, which only exists when billing is on the classpath.
 *
 * <p>Implementations are called with the tenant bound to the tenant context and no platform scope
 * active, because subscriptions and invoices live in the tenant's own schema.
 */
interface PlanChangeSupport {

	/** Whether a plan change can be carried out at all. */
	boolean available();

	Optional<SubscriptionSummary> subscription(String tenantId);

	/** The proration a change to {@code newPlan} would produce, or empty when it cannot be priced. */
	Optional<PlanChangePreview> preview(String tenantId, TenantPlan newPlan);

	PlanChangeOutcome change(String tenantId, TenantPlan newPlan);
}

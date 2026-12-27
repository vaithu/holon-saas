package com.holonplatform.multitenant.admin.console.internal;

import java.util.List;
import java.util.Optional;

import com.holonplatform.multitenant.admin.console.InvoiceSummary;
import com.holonplatform.multitenant.admin.console.SubscriptionSummary;

/**
 * The billing side of the console that is not a plan change, behind a port that mentions no billing
 * type.
 *
 * <p>Billing is an optional dependency, so {@link DefaultTenantConsoleService} must not name a
 * billing class: a class that references a missing type fails to verify the moment the JVM loads
 * the method that uses it. The implementation is created by
 * {@link TenantConsoleBillingAutoConfiguration}, which only exists when billing is on the
 * classpath.
 *
 * <p>Implementations are called with the tenant bound to the tenant context and no platform scope
 * active, because subscriptions and invoices live in the tenant's own schema.
 */
interface BillingSupport {

	/** Whether the console can read and change a subscription at all. */
	boolean available();

	/** The tenant's subscription, or empty when it has none. */
	Optional<SubscriptionSummary> subscription(String tenantId);

	/** One page of the tenant's invoices, newest first. */
	List<InvoiceSummary> invoices(String tenantId, int offset, int limit);

	/** How many invoices the tenant has. */
	long invoiceCount(String tenantId);

	/** One invoice of one tenant, or empty when the tenant has no invoice with that id. */
	Optional<InvoiceSummary> invoice(String tenantId, String invoiceId);

	/**
	 * Cancels the tenant's subscription. Access continues until the end of the paid period.
	 *
	 * @throws com.holonplatform.multitenant.billing.TenantBillingException when there is no
	 *         subscription, or its status cannot be cancelled
	 */
	SubscriptionSummary cancel(String tenantId);
}

package com.holonplatform.multitenant.admin.console.internal;

import java.util.List;
import java.util.Optional;

import com.holonplatform.multitenant.admin.console.InvoiceSummary;
import com.holonplatform.multitenant.admin.console.SubscriptionSummary;
import com.holonplatform.multitenant.billing.Invoice;
import com.holonplatform.multitenant.billing.Subscription;
import com.holonplatform.multitenant.billing.TenantBillingService;
import com.holonplatform.multitenant.permissions.SystemPermissionContext;

/**
 * Billing-module-backed {@link BillingSupport}.
 *
 * <h2>Why the write runs as a system call</h2>
 * <p>Every write of {@code TenantBillingService} carries
 * {@code @RequiresPermission({"BILLING_MANAGE", "ADMIN"})}, which is answered from the tenant's own
 * permission set. An operator has no tenant-bound permissions - they act on the control plane - so
 * the call would always be denied. The console has already authorized the operator through the
 * console authorizer, and enters {@link SystemPermissionContext} for this one call, which is the
 * platform's sanctioned way to run a permission-guarded method on behalf of an authorized system
 * caller. Reads carry no such guard and are called directly.
 */
class TenantBillingSupport implements BillingSupport {

	private final TenantBillingService billingService;

	TenantBillingSupport(TenantBillingService billingService) {
		this.billingService = billingService;
	}

	@Override
	public boolean available() {
		return billingService != null;
	}

	@Override
	public Optional<SubscriptionSummary> subscription(String tenantId) {
		return billingService.findByTenant(tenantId).map(TenantBillingSupport::summary);
	}

	@Override
	public List<InvoiceSummary> invoices(String tenantId, int offset, int limit) {
		return billingService.findInvoices(tenantId, offset, limit).stream().map(TenantBillingSupport::summary)
				.toList();
	}

	@Override
	public long invoiceCount(String tenantId) {
		return billingService.countInvoices(tenantId);
	}

	@Override
	public Optional<InvoiceSummary> invoice(String tenantId, String invoiceId) {
		return billingService.findInvoice(tenantId, invoiceId).map(TenantBillingSupport::summary);
	}

	@Override
	public SubscriptionSummary cancel(String tenantId) {
		return summary(SystemPermissionContext.callAsSystem(() -> billingService.cancel(tenantId)));
	}

	private static SubscriptionSummary summary(Subscription subscription) {
		return new SubscriptionSummary(subscription.tenantId(), subscription.plan(), subscription.status().name(),
				subscription.periodStart(), subscription.periodEnd(), subscription.trialEnd(),
				subscription.cancelledAt());
	}

	private static InvoiceSummary summary(Invoice invoice) {
		return new InvoiceSummary(invoice.invoiceId(), invoice.tenantId(), invoice.amountDue(), invoice.currency(),
				invoice.status() == null ? null : invoice.status().name(), invoice.issuedAt(), invoice.paidAt(),
				invoice.externalRef());
	}
}

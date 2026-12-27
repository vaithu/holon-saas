package com.holonplatform.multitenant.admin.console.internal;

import java.util.List;
import java.util.Optional;

import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.admin.console.InvoiceLineSummary;
import com.holonplatform.multitenant.admin.console.PaymentAttemptSummary;
import com.holonplatform.multitenant.admin.console.PaymentProfileSummary;
import com.holonplatform.multitenant.admin.console.PaymentReceiptSummary;
import com.holonplatform.multitenant.admin.console.PlanUpgradeSummary;
import com.holonplatform.multitenant.admin.console.UpgradeCheckoutOutcome;
import com.holonplatform.multitenant.admin.console.UpgradePreview;

/**
 * The upgrade checkout, payment and receipts of the console, behind a port that mentions no billing
 * type.
 *
 * <p>Billing is an optional dependency, so {@link DefaultTenantConsoleService} must not name a
 * billing class: a class that references a missing type fails to verify the moment the JVM loads
 * the method that uses it. The implementation is created by
 * {@link TenantConsoleBillingAutoConfiguration}, which only exists when billing is on the
 * classpath.
 *
 * <p>Implementations are called with the tenant bound to the tenant context and no platform scope
 * active, because invoices, receipts and upgrades live in the tenant's own schema.
 */
interface UpgradeCheckoutSupport {

	/** Whether the console can start an upgrade checkout, pay an invoice and read receipts at all. */
	boolean available();

	/** What an upgrade to {@code newPlan} would cost, or empty when it cannot be priced. */
	Optional<UpgradePreview> preview(String tenantId, TenantPlan newPlan);

	/**
	 * Raises the invoice for the prorated upgrade and records the pending upgrade the payment will
	 * apply. The plan is not changed here.
	 *
	 * @throws com.holonplatform.multitenant.billing.TenantBillingException when the change is not an
	 *         upgrade, cannot be priced, or the tenant already has a pending upgrade
	 */
	UpgradeCheckoutOutcome start(String tenantId, TenantPlan newPlan);

	/** The tenant's upgrade that is waiting for its invoice to be paid, if there is one. */
	Optional<PlanUpgradeSummary> pendingUpgrade(String tenantId);

	/** Whether a payment gateway is configured; without one, nothing can be charged. */
	boolean paymentGatewayConfigured();

	/** The tenant's payment profile, or empty when it has none. */
	Optional<PaymentProfileSummary> paymentProfile(String tenantId);

	/**
	 * Attempts to pay an invoice with the tenant's default payment method. Only a verified charge
	 * settles it; every other outcome leaves it unpaid and is reported as such.
	 */
	PaymentAttemptSummary pay(String tenantId, String invoiceId);

	/** The receipt of a settled invoice, or empty when none was issued. */
	Optional<PaymentReceiptSummary> receipt(String tenantId, String invoiceId);

	/** The lines of one invoice, in display order. */
	List<InvoiceLineSummary> invoiceLines(String tenantId, String invoiceId);

	/**
	 * The receipt of a settled invoice as a standalone document a browser can print.
	 *
	 * @throws IllegalStateException when no receipt was issued for the invoice
	 */
	ReceiptDocument receiptDocument(String tenantId, String invoiceId);

	/** A document ready to be handed to a browser: a name, a content type and the bytes. */
	record ReceiptDocument(String fileName, String contentType, byte[] content) {
	}
}

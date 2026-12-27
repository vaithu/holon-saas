package com.holonplatform.multitenant.admin.console.internal;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

import com.holonplatform.multitenant.admin.console.PaymentMethodForm;
import com.holonplatform.multitenant.admin.console.PaymentProfileSummary;
import com.holonplatform.multitenant.admin.console.PaymentRefundSummary;
import com.holonplatform.multitenant.billing.PaymentProfile;
import com.holonplatform.multitenant.billing.PaymentRefund;
import com.holonplatform.multitenant.billing.payment.PaymentCollectionService;
import com.holonplatform.multitenant.billing.payment.PaymentMethodType;
import com.holonplatform.multitenant.billing.refund.PaymentRefundService;
import com.holonplatform.multitenant.permissions.SystemPermissionContext;

/**
 * Billing-module-backed {@link PaymentOperationsSupport}.
 *
 * <h2>Why the writes run as a system call</h2>
 * <p>Registering a customer, attaching a payment method and refunding carry
 * {@code @RequiresPermission({"BILLING_MANAGE", "ADMIN"})}, which is answered from the tenant's own
 * permission set. An operator has no tenant-bound permissions - they act on the control plane - so
 * the call would always be denied. The console has already authorized the operator through the
 * console authorizer, and enters {@link SystemPermissionContext} explicitly for this one call,
 * which lasts exactly as long as the call. Reads carry no such guard and are called directly.
 *
 * <h2>What a refund does and does not do here</h2>
 * <p>The refund is recorded by the platform before the gateway is asked, so a screen that reloads
 * after a refund shows it. It does not un-pay the invoice, does not rewrite the receipt and does
 * not move the tenant back to an earlier plan: those are separate decisions an operator takes
 * explicitly, and the screens say so.
 */
class BillingPaymentOperationsSupport implements PaymentOperationsSupport {

	private final PaymentCollectionService paymentCollection;
	private final PaymentRefundService refundService;

	BillingPaymentOperationsSupport(PaymentCollectionService paymentCollection, PaymentRefundService refundService) {
		this.paymentCollection = paymentCollection;
		this.refundService = refundService;
	}

	@Override
	public boolean available() {
		return paymentCollection != null && refundService != null;
	}

	@Override
	public PaymentProfileSummary registerCustomer(String tenantId, String email, String name) {
		PaymentProfile profile = SystemPermissionContext
				.callAsSystem(() -> paymentCollection.registerCustomer(tenantId, email, name));
		return BillingSummaries.profile(profile);
	}

	@Override
	public PaymentProfileSummary attachPaymentMethod(String tenantId, PaymentMethodForm form) {
		Objects.requireNonNull(form, "form must not be null");
		if (form.token() == null || form.token().isBlank()) {
			throw new IllegalArgumentException("A payment method needs the provider token a tokenizer produced");
		}
		PaymentMethodType type = type(form.type());
		PaymentProfile profile = SystemPermissionContext.callAsSystem(() -> paymentCollection.attachPaymentMethod(
				tenantId, form.token().trim(), type, blankToNull(form.last4()),
				form.expMonth() == null ? 0 : form.expMonth(), form.expYear() == null ? 0 : form.expYear()));
		return BillingSummaries.profile(profile);
	}

	@Override
	public List<PaymentRefundSummary> refunds(String tenantId, String invoiceId) {
		return refundService.findByInvoiceId(tenantId, invoiceId).stream().map(BillingSummaries::refund).toList();
	}

	@Override
	public Optional<BigDecimal> refundableAmount(String tenantId, String invoiceId) {
		return refundService.refundableAmount(tenantId, invoiceId);
	}

	@Override
	public PaymentRefundSummary refund(String tenantId, String invoiceId, BigDecimal amount, String idempotencyKey,
			String reason) {
		PaymentRefund refund = SystemPermissionContext
				.callAsSystem(() -> refundService.refund(tenantId, invoiceId, amount, idempotencyKey, reason));
		return BillingSummaries.refund(refund);
	}

	/** The method type the operator chose, defaulting to a card: the commonest method there is. */
	private static PaymentMethodType type(String name) {
		if (name == null || name.isBlank()) {
			return PaymentMethodType.CARD;
		}
		try {
			return PaymentMethodType.valueOf(name.trim().toUpperCase(Locale.ROOT));
		} catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("'" + name + "' is not a payment method type this platform knows "
					+ "(CARD, BANK_ACCOUNT or OTHER)", e);
		}
	}

	private static String blankToNull(String value) {
		return value == null || value.isBlank() ? null : value.trim();
	}
}

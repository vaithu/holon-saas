package com.holonplatform.multitenant.admin.console.internal;

import com.holonplatform.multitenant.admin.console.DunningSummary;
import com.holonplatform.multitenant.admin.console.PaymentProfileSummary;
import com.holonplatform.multitenant.admin.console.PaymentRefundSummary;
import com.holonplatform.multitenant.billing.DunningRecord;
import com.holonplatform.multitenant.billing.PaymentProfile;
import com.holonplatform.multitenant.billing.PaymentRefund;

/**
 * The billing module's own records translated into the console's. Kept in one place so that a
 * screen reading a payment profile through the checkout port and through the payment-operations
 * port is shown the same thing.
 *
 * <p>Only the module's own types appear here, and this class is only loaded by the billing
 * auto-configuration, so the console itself never resolves a billing type.
 */
final class BillingSummaries {

	private BillingSummaries() {
	}

	static PaymentProfileSummary profile(PaymentProfile profile) {
		return new PaymentProfileSummary(profile.tenantId(), profile.providerId(), profile.customerRef(),
				profile.paymentMethodRef(), profile.methodType() == null ? null : profile.methodType().name(),
				profile.last4(), profile.expMonth(), profile.expYear(), profile.updatedAt());
	}

	static PaymentRefundSummary refund(PaymentRefund refund) {
		return new PaymentRefundSummary(refund.refundId(), refund.tenantId(), refund.invoiceId(), refund.sequence(),
				refund.providerChargeRef(), refund.providerRefundRef(), refund.amount(), refund.currency(),
				refund.status() == null ? null : refund.status().name(), refund.reason(), refund.failureCode(),
				refund.message(), refund.requestedAt(), refund.processedAt());
	}

	static DunningSummary dunning(DunningRecord record) {
		return new DunningSummary(record.tenantId(), record.invoiceId(),
				record.state() == null ? null : record.state().name(), record.attempts(), record.nextActionAt(),
				record.graceEndsAt(), record.startedAt(), record.updatedAt(), record.suspendedAt(),
				record.resolvedAt(), record.lastFailureReason());
	}
}

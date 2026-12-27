package com.holonplatform.multitenant.admin.console;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One recorded refund of a settled invoice, as the console shows it. Deliberately free of billing
 * types.
 *
 * @param refundId           the refund id
 * @param tenantId           the tenant whose money was returned
 * @param invoiceId          the refunded invoice
 * @param sequence           one-based position among that invoice's refunds
 * @param providerChargeRef  the provider charge the money came back from
 * @param providerRefundRef  the provider's reference for the refund, or null when none was created
 * @param amount             the refunded amount
 * @param currency           the ISO currency code of {@code amount}
 * @param status             {@code REQUESTED}, {@code SUCCEEDED}, {@code FAILED}, {@code PENDING} or
 *                           {@code UNKNOWN}
 * @param reason             why the refund was made, or null
 * @param failureCode        short failure code, or null
 * @param message            what the gateway said, or null
 * @param requestedAt        when the refund was asked for
 * @param processedAt        when the gateway answered, or null while the request is open
 */
public record PaymentRefundSummary(String refundId, String tenantId, String invoiceId, int sequence,
		String providerChargeRef, String providerRefundRef, BigDecimal amount, String currency, String status,
		String reason, String failureCode, String message, Instant requestedAt, Instant processedAt) {

	/** Whether the gateway confirmed the refund. */
	public boolean isSettled() {
		return "SUCCEEDED".equals(status);
	}

	/** Whether this refund still holds its amount against what can be refunded. */
	public boolean reservesAmount() {
		return !"FAILED".equals(status);
	}
}

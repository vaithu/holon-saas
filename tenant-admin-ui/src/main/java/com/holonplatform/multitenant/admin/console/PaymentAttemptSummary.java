package com.holonplatform.multitenant.admin.console;

/**
 * What one attempt to pay an invoice ended in.
 *
 * <p>The outcome is the platform's own name, and only two of them mean the invoice is paid:
 * {@code SETTLED} (this attempt paid it) and {@code ALREADY_PAID} (it was paid before). Everything
 * else - a decline, a pending charge, an unknown provider response, a verification failure, no
 * gateway, no payment method - leaves the invoice unpaid, and the screen says so instead of
 * implying a payment happened.
 *
 * @param outcome           the platform's outcome name
 * @param invoiceId         the invoice that was attempted
 * @param providerChargeRef the provider's charge reference, or null when none was made
 * @param message           what the platform said about the attempt
 */
public record PaymentAttemptSummary(String outcome, String invoiceId, String providerChargeRef, String message) {

	/** Whether the invoice is paid after this attempt. */
	public boolean isPaid() {
		return "SETTLED".equals(outcome) || "ALREADY_PAID".equals(outcome);
	}
}

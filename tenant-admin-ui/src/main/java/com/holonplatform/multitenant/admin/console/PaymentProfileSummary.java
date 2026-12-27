package com.holonplatform.multitenant.admin.console;

import java.time.Instant;

/**
 * The payment method a tenant's invoices are charged to, as the console shows it. Deliberately free
 * of billing types, and of anything a screen must not render: only the opaque provider references
 * and the last four digits the provider itself returned.
 *
 * @param tenantId          the tenant
 * @param providerId        the gateway that issued the customer
 * @param customerRef       the provider's customer reference
 * @param paymentMethodRef  the provider's payment-method reference, or null when none is attached
 * @param methodType        the method type name, or null
 * @param last4             the last four digits, or null
 * @param expMonth          expiry month, or null
 * @param expYear           expiry year, or null
 * @param updatedAt         when the profile was last changed
 */
public record PaymentProfileSummary(String tenantId, String providerId, String customerRef, String paymentMethodRef,
		String methodType, String last4, Integer expMonth, Integer expYear, Instant updatedAt) {

	/** Whether a method is attached, which is what a charge needs. */
	public boolean hasMethod() {
		return paymentMethodRef != null && !paymentMethodRef.isBlank();
	}

	/** The method as an operator reads it, e.g. {@code Card •••• 4242}, or an em dash when none is attached. */
	public String getMethodLabel() {
		if (!hasMethod()) {
			return "—";
		}
		String type = methodType == null || methodType.isBlank() ? "Method" : methodType.toLowerCase(java.util.Locale.ROOT);
		type = Character.toUpperCase(type.charAt(0)) + type.substring(1);
		return last4 == null || last4.isBlank() ? type : type + " •••• " + last4;
	}
}

package com.holonplatform.multitenant.admin.console;

/**
 * What an operator supplies to attach a payment method to a tenant's provider customer.
 *
 * <p>The token is the one a client-side tokenizer produced: this console never sees card data, and
 * the platform stores only the provider's own references. The last four digits and the expiry are
 * what the provider returned with the token and are shown for display.
 *
 * @param token    the provider's payment-method token; must not be blank
 * @param type     the method type name ({@code CARD}, {@code BANK_ACCOUNT} or {@code OTHER})
 * @param last4    the last four digits, or null
 * @param expMonth the expiry month, or null when unknown
 * @param expYear  the expiry year, or null when unknown
 */
public record PaymentMethodForm(String token, String type, String last4, Integer expMonth, Integer expYear) {
}

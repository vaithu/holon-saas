package com.holonplatform.multitenant.billing.pricing;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Objects;

/**
 * List price of a plan for one billing period.
 *
 * @param amount   price; must not be null or negative (a free plan is zero, not null)
 * @param currency ISO 4217 currency code (normalised to upper case)
 */
public record PlanPrice(BigDecimal amount, String currency) {

    public PlanPrice {
        Objects.requireNonNull(amount, "amount must not be null");
        if (amount.signum() < 0) {
            throw new IllegalArgumentException("amount must not be negative");
        }
        Objects.requireNonNull(currency, "currency must not be null");
        currency = currency.trim().toUpperCase(Locale.ROOT);
        if (currency.length() != 3) {
            throw new IllegalArgumentException("currency must be a 3-letter ISO 4217 code");
        }
    }
}

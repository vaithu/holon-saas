package com.holonplatform.multitenant.billing.pricing;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Objects;

/**
 * Price of one unit of a usage metric.
 *
 * @param unitPrice   price per unit; must not be null or negative
 * @param currency    ISO 4217 currency code (normalised to upper case)
 * @param description human-readable line item description; may be null (callers fall back to
 *                    the metric key)
 */
public record UsagePrice(BigDecimal unitPrice, String currency, String description) {

    public UsagePrice {
        Objects.requireNonNull(unitPrice, "unitPrice must not be null");
        if (unitPrice.signum() < 0) {
            throw new IllegalArgumentException("unitPrice must not be negative");
        }
        Objects.requireNonNull(currency, "currency must not be null");
        currency = currency.trim().toUpperCase(Locale.ROOT);
        if (currency.length() != 3) {
            throw new IllegalArgumentException("currency must be a 3-letter ISO 4217 code");
        }
    }
}

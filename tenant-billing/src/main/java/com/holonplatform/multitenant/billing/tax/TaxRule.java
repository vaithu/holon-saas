package com.holonplatform.multitenant.billing.tax;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * An explicit tax rule: a rate expressed as a fraction (0.10 = 10%), the monetary scale to round
 * to, and the {@link RoundingMode} to use.
 *
 * <p>The rounding mode is part of the rule rather than a hidden default because the same amount
 * can legitimately produce different tax under HALF_UP and HALF_EVEN, and which one is legally
 * correct depends on the jurisdiction. Callers must choose it; the framework never decides
 * silently.
 *
 * @param name         rule name (e.g. {@code "GST"}); must not be blank
 * @param rate         tax rate as a fraction; must not be null or negative
 * @param scale        number of decimal places for tax and total; 0..6
 * @param roundingMode rounding mode applied to tax and total; must not be null
 */
public record TaxRule(String name, BigDecimal rate, int scale, RoundingMode roundingMode) {

    public TaxRule {
        Objects.requireNonNull(name, "name must not be null");
        if (name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        Objects.requireNonNull(rate, "rate must not be null");
        if (rate.signum() < 0) {
            throw new IllegalArgumentException("rate must not be negative");
        }
        if (scale < 0 || scale > 6) {
            throw new IllegalArgumentException("scale must be between 0 and 6");
        }
        Objects.requireNonNull(roundingMode, "roundingMode must not be null");
    }
}

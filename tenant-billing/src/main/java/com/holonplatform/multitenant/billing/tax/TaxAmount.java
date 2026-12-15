package com.holonplatform.multitenant.billing.tax;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * Result of applying a {@link TaxRule} to a net amount.
 *
 * @param taxableAmount net amount (already at the rule's scale)
 * @param taxRate       rate that was applied
 * @param taxAmount     computed tax
 * @param totalAmount   {@code taxableAmount + taxAmount}
 * @param currency      ISO 4217 currency code
 * @param roundingMode  rounding mode used
 */
public record TaxAmount(BigDecimal taxableAmount, BigDecimal taxRate, BigDecimal taxAmount,
        BigDecimal totalAmount, String currency, RoundingMode roundingMode) {

    public TaxAmount {
        Objects.requireNonNull(taxableAmount, "taxableAmount must not be null");
        Objects.requireNonNull(taxRate, "taxRate must not be null");
        Objects.requireNonNull(taxAmount, "taxAmount must not be null");
        Objects.requireNonNull(totalAmount, "totalAmount must not be null");
        Objects.requireNonNull(currency, "currency must not be null");
        Objects.requireNonNull(roundingMode, "roundingMode must not be null");
    }
}

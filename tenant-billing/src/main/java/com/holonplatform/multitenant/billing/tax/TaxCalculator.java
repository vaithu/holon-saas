package com.holonplatform.multitenant.billing.tax;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Objects;

/**
 * Applies a {@link TaxRule} to a net monetary amount with the rule's explicit rounding mode and
 * scale.
 *
 * <p>Stateless and dependency-free so it can be unit-tested directly and reused by both
 * usage-invoice assembly and renewal invoicing. All arithmetic is {@link BigDecimal}; no
 * {@code double} ever touches money.
 */
public class TaxCalculator {

    /**
     * Computes tax and total for a net amount.
     *
     * @param currency      ISO 4217 code, normalised to upper case
     * @param taxableAmount net amount; must not be null or negative
     * @param rule          tax rule carrying rate, scale and rounding mode; must not be null
     * @return the computed tax breakdown; never null
     */
    public TaxAmount calculate(String currency, BigDecimal taxableAmount, TaxRule rule) {
        Objects.requireNonNull(currency, "currency must not be null");
        if (currency.isBlank()) {
            throw new IllegalArgumentException("currency must not be blank");
        }
        Objects.requireNonNull(taxableAmount, "taxableAmount must not be null");
        if (taxableAmount.signum() < 0) {
            throw new IllegalArgumentException("taxableAmount must not be negative");
        }
        Objects.requireNonNull(rule, "rule must not be null");

        BigDecimal net = taxableAmount.setScale(rule.scale(), rule.roundingMode());
        BigDecimal tax = taxableAmount.multiply(rule.rate()).setScale(rule.scale(), rule.roundingMode());
        BigDecimal total = net.add(tax).setScale(rule.scale(), rule.roundingMode());
        return new TaxAmount(net, rule.rate(), tax, total, currency.trim().toUpperCase(Locale.ROOT),
                rule.roundingMode());
    }
}

package com.holonplatform.multitenant.billing.invoicing;

import java.util.Locale;
import java.util.Objects;

/**
 * Formats a numeric invoice sequence value with a prefix and zero padding (e.g.
 * {@code INV-000042}).
 *
 * <p>Locale-independent on purpose: {@link String#format} with the JVM default locale could use
 * non-ASCII digits in some locales, producing invoice numbers that are not sortable or
 * searchable as plain ASCII.
 */
public final class InvoiceNumberFormatter {

    private final String prefix;
    private final int padding;

    /**
     * @param prefix  prefix prepended to every number; may be empty, must not be null
     * @param padding minimum number of digits; must be between 1 and 18
     */
    public InvoiceNumberFormatter(String prefix, int padding) {
        this.prefix = Objects.requireNonNull(prefix, "prefix must not be null");
        if (padding < 1 || padding > 18) {
            throw new IllegalArgumentException("padding must be between 1 and 18");
        }
        this.padding = padding;
    }

    public String getPrefix() {
        return prefix;
    }

    public int getPadding() {
        return padding;
    }

    /**
     * Formats {@code number}. Negative numbers are rejected: an invoice number is an ordinal.
     */
    public String format(long number) {
        if (number < 0) {
            throw new IllegalArgumentException("invoice number must not be negative");
        }
        return String.format(Locale.ROOT, "%s%0" + padding + "d", prefix, number);
    }
}

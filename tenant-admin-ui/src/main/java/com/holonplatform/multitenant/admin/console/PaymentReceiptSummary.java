package com.holonplatform.multitenant.admin.console;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * The receipt issued when an invoice was settled, as the console shows it. Deliberately free of
 * billing types.
 *
 * @param receiptId         the receipt id, derived from the invoice id
 * @param tenantId          the tenant that paid
 * @param invoiceId         the settled invoice
 * @param amount            what was paid, as the invoice stated it
 * @param currency          the ISO currency code of {@code amount}
 * @param paidAt            when the payment was recorded
 * @param issuedAt          when the receipt was written
 * @param providerId        the gateway that settled it, or null when no gateway was involved
 * @param providerChargeRef the provider's charge reference, or null when no charge was made
 * @param description       what was paid for, in one sentence
 */
public record PaymentReceiptSummary(String receiptId, String tenantId, String invoiceId, BigDecimal amount,
		String currency, Instant paidAt, Instant issuedAt, String providerId, String providerChargeRef,
		String description) {
}

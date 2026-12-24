package com.holonplatform.multitenant.admin.console;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One invoice of a tenant, as the console shows it. Deliberately free of billing types: the billing
 * module is an optional dependency, so the screens read this instead of the entity.
 *
 * @param invoiceId   the invoice id
 * @param tenantId    the tenant it was issued to
 * @param amountDue   what is owed
 * @param currency    the ISO currency code of {@code amountDue}
 * @param status      the invoice status name, e.g. {@code OPEN} or {@code PAID}
 * @param issuedAt    when it was issued
 * @param paidAt      when it was settled, or null
 * @param externalRef the payment provider's reference, or null
 */
public record InvoiceSummary(String invoiceId, String tenantId, BigDecimal amountDue, String currency, String status,
		Instant issuedAt, Instant paidAt, String externalRef) {
}

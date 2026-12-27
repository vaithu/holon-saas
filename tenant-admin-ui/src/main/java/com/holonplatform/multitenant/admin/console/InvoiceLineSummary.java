package com.holonplatform.multitenant.admin.console;

import java.math.BigDecimal;

/**
 * One line of an invoice, as the console shows it. Deliberately free of billing types.
 *
 * @param lineItemId  the line's id
 * @param invoiceId   the invoice it belongs to
 * @param lineNumber  one-based display order within the invoice
 * @param description what the line is for
 * @param quantity    the metered quantity, or null for a line that is not metered
 * @param unitPrice   the unit price, or null
 * @param amount      the net amount of the line; negative for a credit
 * @param taxAmount   the tax applied to the line
 * @param currency    the ISO currency code
 */
public record InvoiceLineSummary(String lineItemId, String invoiceId, int lineNumber, String description,
		BigDecimal quantity, BigDecimal unitPrice, BigDecimal amount, BigDecimal taxAmount, String currency) {
}

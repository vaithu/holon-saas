package com.holonplatform.multitenant.billing.invoicing;

/**
 * Allocates the next invoice number for a tenant.
 *
 * <h2>Gap-free requirement</h2>
 * <p>The shipped implementation allocates from a counter row in the tenant schema. To be
 * gap-free it must be called <em>inside the same transaction</em> that persists the invoice: if
 * the invoice insert rolls back, the counter increment rolls back with it. A caller that
 * allocates a number and then fails to write the invoice outside a transaction leaves a gap and
 * has violated this contract.
 *
 * <h2>Fail closed</h2>
 * <p>There is no fallback to a timestamp, UUID or "count + 1" scan: an implementation that
 * cannot prove it allocated the next number must throw
 * {@link com.holonplatform.multitenant.billing.TenantBillingException} rather than guess.
 *
 * <p>The shipped {@code DatabaseInvoiceNumberGenerator} numbers per tenant (the counter lives
 * in the tenant schema). An application that needs platform-wide sequential numbers supplies
 * its own implementation as a bean; the auto-configuration backs off.
 */
public interface InvoiceNumberGenerator {

    /**
     * Returns the next formatted invoice number for the tenant.
     *
     * @param tenantId tenant the invoice belongs to; must not be null
     * @return the next invoice number, never null or blank
     */
    String nextInvoiceNumber(String tenantId);
}

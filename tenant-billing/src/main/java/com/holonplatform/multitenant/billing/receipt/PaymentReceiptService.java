package com.holonplatform.multitenant.billing.receipt;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.billing.Invoice;
import com.holonplatform.multitenant.billing.PaymentReceipt;
import com.holonplatform.multitenant.billing.TenantBillingException;
import com.holonplatform.multitenant.billing.internal.PaymentReceiptDatastoreHelper;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Issues and reads the receipts of settled invoices.
 *
 * <h2>One receipt per invoice, written once</h2>
 * <p>Issuing is idempotent: the receipt id is derived from the invoice id, so a second
 * confirmation of the same payment - a dunning retry that arrives after a webhook, a replayed
 * provider callback - finds the stored receipt and returns it instead of writing a second one.
 * The receipt is never updated afterwards, so what it says about a payment stays true.
 *
 * <h2>Money is never guessed</h2>
 * <p>The amount and currency are copied from the invoice that was settled, not recomputed from a
 * plan price or a proration: the invoice is the authority on what was owed, and the receipt
 * records what was paid for it.
 */
public class PaymentReceiptService {

    private static final Logger log = LoggerFactory.getLogger(PaymentReceiptService.class);

    private final PaymentReceiptDatastoreHelper helper;

    public PaymentReceiptService(PaymentReceiptDatastoreHelper helper) {
        this.helper = Objects.requireNonNull(helper, "helper must not be null");
    }

    /**
     * Issues the receipt of a settled invoice, or returns the one that already exists.
     *
     * @param tenantId          tenant; must not be null
     * @param invoice           the settled invoice; must not be null and must belong to the tenant
     * @param paidAt            when the payment was recorded; must not be null
     * @param providerId        the gateway that settled it, or null when none did
     * @param providerChargeRef the gateway's charge reference, or null when no charge was made
     * @param description       what was paid for, in one sentence; must not be blank
     * @return the stored receipt; never null
     * @throws TenantBillingException when the invoice belongs to another tenant
     */
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public PaymentReceipt issue(String tenantId, Invoice invoice, Instant paidAt, String providerId,
            String providerChargeRef, String description) {
        requireTenant(tenantId);
        Objects.requireNonNull(invoice, "invoice must not be null");
        Objects.requireNonNull(paidAt, "paidAt must not be null");
        if (!invoice.tenantId().equals(tenantId)) {
            throw new TenantBillingException(tenantId,
                    "Invoice '" + invoice.invoiceId() + "' belongs to another tenant; refusing to receipt it");
        }
        if (description == null || description.isBlank()) {
            throw new IllegalArgumentException("description must not be blank");
        }
        String receiptId = PaymentReceipt.receiptIdFor(invoice.invoiceId());
        Optional<PaymentReceipt> existing = helper.findById(receiptId);
        if (existing.isPresent()) {
            log.debug("Receipt '{}' was already issued for invoice '{}'", receiptId, invoice.invoiceId());
            return existing.get();
        }
        PaymentReceipt receipt = new PaymentReceipt(receiptId, tenantId, invoice.invoiceId(), invoice.amountDue(),
                invoice.currency(), paidAt, Instant.now(), providerId, providerChargeRef, description.trim());
        PaymentReceipt stored = helper.insert(receipt);
        log.info("Issued receipt '{}' for invoice '{}' (tenant '{}')", receiptId, invoice.invoiceId(), tenantId);
        return stored;
    }

    /** The receipt of one invoice of one tenant, if one was issued. */
    public Optional<PaymentReceipt> findByInvoiceId(String tenantId, String invoiceId) {
        requireTenant(tenantId);
        Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        return helper.findByInvoiceId(tenantId, invoiceId);
    }

    /** One page of the tenant's receipts, newest payment first. */
    public List<PaymentReceipt> findByTenant(String tenantId, int offset, int limit) {
        requireTenant(tenantId);
        if (offset < 0) {
            throw new IllegalArgumentException("offset must not be negative");
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be greater than zero");
        }
        return helper.findByTenant(tenantId, offset, limit);
    }

    /** How many receipts the tenant has. */
    public long countByTenant(String tenantId) {
        requireTenant(tenantId);
        return helper.countByTenant(tenantId);
    }

    private static void requireTenant(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        if (tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId must not be blank");
        }
        TenantContext.requireMatchingTenant(tenantId);
    }
}

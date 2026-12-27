package com.holonplatform.multitenant.billing.event;

import org.springframework.context.ApplicationEvent;

import java.time.Instant;
import java.util.Objects;

/**
 * Published after commit when an invoice moves to {@code PAID}.
 *
 * <p>This is the framework's single "an invoice was paid" signal. Every path that settles an
 * invoice - a console payment, a dunning retry, a renewal collection, an inbound webhook, an
 * external billing system replaying a paid invoice - goes through
 * {@code TenantBillingService.markInvoicePaid}, so a listener registered for this event sees all
 * of them without having to know which one it was. It is emitted after commit, so a listener never
 * reacts to a payment that rolled back.
 *
 * <h2>What it carries, and what it does not</h2>
 * <p>The tenant, the invoice, when it was paid and - when a gateway charge settled it - the
 * provider's charge reference. It carries no amount and no currency: the invoice row is the
 * authority on those, and a listener that needs them reads the invoice rather than trusting a
 * copy that could disagree with it.
 */
public class InvoicePaidEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1L;

    private final String tenantId;
    private final String invoiceId;
    private final Instant paidAt;
    private final String providerChargeRef;

    /**
     * @param source            the publisher; must not be null
     * @param tenantId          the tenant whose invoice was paid; must not be null
     * @param invoiceId         the settled invoice; must not be null
     * @param paidAt            when the payment was recorded; must not be null
     * @param providerChargeRef the gateway's charge reference, or null when no charge was made
     *                          (a zero-amount invoice) or the settling path had none (a webhook)
     */
    public InvoicePaidEvent(Object source, String tenantId, String invoiceId, Instant paidAt,
            String providerChargeRef) {
        super(source);
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
        this.invoiceId = Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        this.paidAt = Objects.requireNonNull(paidAt, "paidAt must not be null");
        this.providerChargeRef = providerChargeRef;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getInvoiceId() {
        return invoiceId;
    }

    public Instant getPaidAt() {
        return paidAt;
    }

    /** The gateway's charge reference, or null when the settling path had none. */
    public String getProviderChargeRef() {
        return providerChargeRef;
    }

    @Override
    public String toString() {
        return "InvoicePaidEvent[tenantId=" + tenantId + ", invoiceId=" + invoiceId + ", paidAt=" + paidAt
                + ", providerChargeRef=" + providerChargeRef + "]";
    }
}

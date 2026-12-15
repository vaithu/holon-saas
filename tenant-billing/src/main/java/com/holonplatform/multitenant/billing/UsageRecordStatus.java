package com.holonplatform.multitenant.billing;

/**
 * Lifecycle of a metered usage record.
 *
 * <p>A record is created {@link #RECORDED} and only ever moves to {@link #INVOICED} when an
 * invoice line item has been persisted for it. {@link #VOID} is for records an application has
 * explicitly invalidated before billing; voided records are never aggregated. The state is
 * deliberately persisted rather than inferred from timestamps: "has this been billed?" must be
 * answerable after the invoice is written, and a reconciliation job must be able to detect
 * records that were marked invoiced for an invoice that no longer exists.
 */
public enum UsageRecordStatus {

    /** Recorded and not yet billed. */
    RECORDED,

    /** Included in an invoice line item; {@code invoiceId} points at that invoice. */
    INVOICED,

    /** Explicitly invalidated before billing; never aggregated. */
    VOID
}

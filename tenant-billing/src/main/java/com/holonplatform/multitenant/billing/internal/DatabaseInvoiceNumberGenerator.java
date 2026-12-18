package com.holonplatform.multitenant.billing.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.billing.InvoiceNumberSequence;
import com.holonplatform.multitenant.billing.TenantBillingException;
import com.holonplatform.multitenant.billing.invoicing.InvoiceNumberFormatter;
import com.holonplatform.multitenant.billing.invoicing.InvoiceNumberGenerator;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Counter-backed {@link InvoiceNumberGenerator} using the tenant-schema
 * {@code tenant_billing_invoice_sequence} table.
 *
 * <p>Allocation is a short compare-and-set loop: read the counter, try to bump it from the value
 * read to {@code value + 1}, and retry if another writer won. The number returned is the value
 * written, so no two committed callers can ever receive the same number. The loop is bounded
 * (32 attempts); exceeding it throws rather than guessing and is a symptom of extreme
 * contention, not something to paper over.
 *
 * <p>The counter row is created lazily; two concurrent first-time callers race on the insert and
 * the loser retries the read. No transaction is opened here — the caller's transaction (which
 * also writes the invoice) makes the increment and the invoice atomic.
 *
 * <p>Allocating a number is part of invoice issuance, so it carries
 * {@code @RequiresPermission({"BILLING_MANAGE", "ADMIN"})}: a caller that could allocate numbers
 * without billing rights could consume the gap-free sequence. Callers that already hold the
 * permission (or run inside {@link com.holonplatform.multitenant.permissions.SystemPermissionContext},
 * such as the renewal and usage-reconciliation jobs) pass unchanged.
 */
public class DatabaseInvoiceNumberGenerator implements InvoiceNumberGenerator {

    /** Sequence key used inside the (per-tenant) schema. */
    public static final String DEFAULT_SEQUENCE_KEY = "invoice";

    private static final int MAX_CAS_ATTEMPTS = 32;

    private final InvoiceNumberSequenceDatastoreHelper sequenceHelper;
    private final InvoiceNumberFormatter formatter;

    public DatabaseInvoiceNumberGenerator(InvoiceNumberSequenceDatastoreHelper sequenceHelper,
            InvoiceNumberFormatter formatter) {
        this.sequenceHelper = Objects.requireNonNull(sequenceHelper, "sequenceHelper must not be null");
        this.formatter = Objects.requireNonNull(formatter, "formatter must not be null");
    }

    @Override
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public String nextInvoiceNumber(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        return formatter.format(nextValue(tenantId));
    }

    private long nextValue(String tenantId) {
        for (int attempt = 0; attempt < MAX_CAS_ATTEMPTS; attempt++) {
            Optional<InvoiceNumberSequence> existing = sequenceHelper.findByKey(DEFAULT_SEQUENCE_KEY);
            if (existing.isEmpty()) {
                long first = 1L;
                try {
                    sequenceHelper.insert(new InvoiceNumberSequence(DEFAULT_SEQUENCE_KEY, first, Instant.now()));
                    return first;
                } catch (RuntimeException ex) {
                    if (DatastoreConstraintUtils.isConstraintViolation(ex)) {
                        continue; // another caller created the row first; re-read it
                    }
                    throw ex;
                }
            }
            long current = existing.get().getCurrentValue();
            long next = current + 1L;
            long affected = sequenceHelper.compareAndIncrement(DEFAULT_SEQUENCE_KEY, current, next, Instant.now());
            if (affected == 1L) {
                return next;
            }
        }
        throw new TenantBillingException(tenantId,
                "Could not allocate an invoice number for tenant '" + tenantId + "' after "
                        + MAX_CAS_ATTEMPTS + " compare-and-set attempts; refusing to guess a number");
    }
}

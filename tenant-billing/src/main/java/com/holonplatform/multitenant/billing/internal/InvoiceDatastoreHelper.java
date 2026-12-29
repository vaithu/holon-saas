package com.holonplatform.multitenant.billing.internal;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.core.datastore.beans.BeanDatastoreHelper;
import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.multitenant.billing.Invoice;
import com.holonplatform.multitenant.billing.InvoiceProperties;
import com.holonplatform.multitenant.billing.InvoiceStatus;
import com.holonplatform.multitenant.config.TenantCoreBeanPropertyFix;
import org.springframework.data.domain.Pageable;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Holon Datastore-based helper for {@link Invoice} persistence.
 *
 * <p>Wraps Holon's BeanDatastoreHelper for type-safe query operations on invoice management.
 *
 * <p>Registered explicitly as a {@code @Bean} by
 * {@link com.holonplatform.multitenant.billing.config.TenantBillingAutoConfiguration} rather
 * than {@code @Component}-scanned — this class lives in an internal package outside any
 * consuming application's own base package, so component-scanning would never find it.
 *
 * <h2>Writes</h2>
 * <ul>
 *   <li>{@link #insert(Invoice)} for new invoices,</li>
 *   <li>{@link #markPaid(String, Instant)} for the one legal in-place status change, expressed
 *       as a guarded {@code UPDATE ... WHERE status <> 'PAID'} so a stale copy can never reopen
 *       a settled invoice,</li>
 *   <li>{@link #deleteByTenantId(String)} as a single bulk {@code DELETE}.</li>
 * </ul>
 */
public class InvoiceDatastoreHelper {

    private final BeanDatastoreHelper<Invoice> helper;

    public InvoiceDatastoreHelper(Datastore datastore) {
        Objects.requireNonNull(datastore, "datastore must not be null");
        // Register the exclusion rule before Holon caches this entity's PropertySet, so
        // computed getters (e.g. Invoice#isPaid()) never leak into generated HQL.
        TenantCoreBeanPropertyFix.ensureRegistered();
        this.helper = BeanDatastoreHelper.of(datastore, Invoice.class);
    }

    /**
     * Insert a new invoice.
     *
     * @param invoice the invoice to insert; must not be null
     * @return the stored invoice
     */
    public Invoice insert(Invoice invoice) {
        Objects.requireNonNull(invoice, "invoice must not be null");
        return helper.insert(invoice).getResult().orElse(invoice);
    }

    /**
     * Unconditional upsert.
     *
     * @deprecated overwrites an existing invoice row, which is how a stale copy of a PAID
     *             invoice reverted it to OPEN; use {@link #insert(Invoice)} or
     *             {@link #markPaid(String, Instant)}.
     */
    @Deprecated
    public Invoice save(Invoice invoice) {
        Objects.requireNonNull(invoice, "invoice must not be null");
        return helper.save(invoice).getResult().orElse(invoice);
    }

    /**
     * Marks an invoice as paid with a guarded update.
     *
     * <p>The {@code UPDATE} carries {@code status <> PAID} in its filter, so the transition is
     * monotonic at the database level: two concurrent payment confirmations both succeed with
     * an affected count of {@code 1} and {@code 0} respectively, and the first one's
     * {@code paidAt} is never overwritten.
     *
     * @param invoiceId the invoice to settle; must not be null
     * @param paidAt    when the payment was recorded; must not be null
     * @return the number of rows updated — {@code 0} when the invoice was already paid (or
     *         does not exist)
     */
    public long markPaid(String invoiceId, Instant paidAt) {
        Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        Objects.requireNonNull(paidAt, "paidAt must not be null");
        return helper.bulkUpdate(
                        QueryFilter.eq(InvoiceProperties.INVOICE_ID, invoiceId)
                                // Invoice ids repeat across tenants (per-tenant numbering), and the
                                // platform table holds them all: without the tenant predicate this
                                // update could settle another tenant's invoice.
                                .and(QueryFilter.eq(InvoiceProperties.TENANT_ID,
                                        BillingTenantScope.requireCurrentTenantId("settle an invoice")))
                                .and(QueryFilter.neq(InvoiceProperties.STATUS, InvoiceStatus.PAID)))
                // Typed properties: the by-name overload binds a String, which Hibernate rejects
                // against the @Enumerated status field.
                .set(InvoiceProperties.STATUS, InvoiceStatus.PAID)
                .set(InvoiceProperties.PAID_AT, paidAt)
                .execute()
                .getAffectedCount();
    }

    /**
     * Marks an OPEN invoice as {@link InvoiceStatus#PAST_DUE} with a guarded update.
     *
     * <p>The filter requires the row to still be {@code OPEN}: a paid invoice can never be
     * reverted to past-due by a late failure notification, and an already past-due invoice is
     * left alone (idempotent).
     *
     * @param invoiceId the invoice; must not be null
     * @return the number of rows updated — {@code 0} when the invoice is not OPEN
     */
    public long markPastDue(String invoiceId) {
        Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        return helper.bulkUpdate(
                        QueryFilter.eq(InvoiceProperties.INVOICE_ID, invoiceId)
                                .and(QueryFilter.eq(InvoiceProperties.TENANT_ID,
                                        BillingTenantScope.requireCurrentTenantId("mark an invoice past due")))
                                .and(QueryFilter.eq(InvoiceProperties.STATUS, InvoiceStatus.OPEN)))
                .set(InvoiceProperties.STATUS, InvoiceStatus.PAST_DUE)
                .execute()
                .getAffectedCount();
    }

    /**
     * Returns {@code true} if the tenant has any PAID invoice issued at or after {@code since}.
     *
     * <p>Used by renewal to avoid raising a second renewal invoice when a period was already
     * paid (for example manually or through an earlier dunning recovery).
     *
     * @param tenantId the tenant; must not be null
     * @param since    inclusive lower bound on {@code issuedAt}; must not be null
     */
    public boolean existsPaidInvoiceSince(String tenantId, Instant since) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(since, "since must not be null");
        try (Stream<Invoice> results = helper.findTop(1,
                QueryFilter.eq(InvoiceProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(InvoiceProperties.STATUS, InvoiceStatus.PAID))
                        .and(QueryFilter.goe(InvoiceProperties.ISSUED_AT, since)))) {
            return results.findFirst().isPresent();
        }
    }

    public Optional<Invoice> findById(String invoiceId) {
        try (Stream<Invoice> results = helper.findTop(1,
                QueryFilter.eq(InvoiceProperties.INVOICE_ID, invoiceId)
                        .and(QueryFilter.eq(InvoiceProperties.TENANT_ID,
                                BillingTenantScope.requireCurrentTenantId("read an invoice"))))) {
            return results.findFirst();
        }
    }

    /**
     * Find an invoice by its external billing-system reference.
     *
     * <p>Used as the idempotency key for payment-provider callbacks: a provider that replays the
     * same webhook must not create a second invoice row.
     *
     * @param externalRef the external reference; must not be null or blank
     * @return the invoice carrying that reference, if any
     */
    public Optional<Invoice> findByExternalRef(String externalRef) {
        Objects.requireNonNull(externalRef, "externalRef must not be null");
        try (Stream<Invoice> results = helper.findTop(1,
                QueryFilter.eq(InvoiceProperties.EXTERNAL_REF, externalRef)
                        .and(QueryFilter.eq(InvoiceProperties.TENANT_ID,
                                BillingTenantScope.requireCurrentTenantId("look an invoice up by its "
                                        + "external reference"))))) {
            return results.findFirst();
        }
    }

    /**
     * Find all invoices of a tenant, newest first.
     *
     * @deprecated loads every invoice; use {@link #findByTenant(String, int, int)}.
     */
    @Deprecated
    public List<Invoice> findByTenant(String tenantId) {
        try (Stream<Invoice> results = helper.findAll(
                QueryFilter.eq(InvoiceProperties.TENANT_ID, tenantId),
                InvoiceProperties.ISSUED_AT.desc())) {
            return results.toList();
        }
    }

    /**
     * Find a page of invoices of a tenant, newest first, with the pagination applied in the
     * query.
     *
     * @param tenantId the tenant; must not be null
     * @param offset   zero-based start index
     * @param limit    maximum rows
     * @return the requested page, never null
     */
    public List<Invoice> findByTenant(String tenantId, int offset, int limit) {
        try (Stream<Invoice> results = helper.findSlice(limit, offset,
                QueryFilter.eq(InvoiceProperties.TENANT_ID, tenantId),
                InvoiceProperties.ISSUED_AT.desc())) {
            return results.toList();
        }
    }

    public List<Invoice> findByTenantWithPagination(String tenantId, Pageable pageable) {
        Objects.requireNonNull(pageable, "pageable must not be null");
        try (Stream<Invoice> results = helper.findPage(pageable.getPageNumber(),
                pageable.getPageSize(),
                QueryFilter.eq(InvoiceProperties.TENANT_ID, tenantId),
                InvoiceProperties.ISSUED_AT.desc())) {
            return results.toList();
        }
    }

    public List<Invoice> findByStatus(String tenantId, InvoiceStatus status) {
        try (Stream<Invoice> results = helper.findAll(
                QueryFilter.eq(InvoiceProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(InvoiceProperties.STATUS, status)),
                InvoiceProperties.ISSUED_AT.desc())) {
            return results.toList();
        }
    }

    public long countByTenant(String tenantId) {
        return helper.count(QueryFilter.eq(InvoiceProperties.TENANT_ID, tenantId));
    }

    /**
     * Delete a single invoice in one statement.
     *
     * @param invoiceId the invoice to delete; must not be null
     * @return the number of rows deleted
     */
    public long deleteById(String invoiceId) {
        Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        return helper.bulkDelete(QueryFilter.eq(InvoiceProperties.INVOICE_ID, invoiceId)
                        .and(QueryFilter.eq(InvoiceProperties.TENANT_ID,
                                BillingTenantScope.requireCurrentTenantId("delete an invoice"))))
                .getAffectedCount();
    }

    /**
     * Delete every invoice of a tenant in one bulk statement.
     *
     * @param tenantId the tenant; must not be null
     * @return the number of rows deleted
     */
    public long deleteByTenantId(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return helper.bulkDelete(QueryFilter.eq(InvoiceProperties.TENANT_ID, tenantId))
                .getAffectedCount();
    }
}

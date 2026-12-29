package com.holonplatform.multitenant.billing.internal;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.core.datastore.beans.BeanDatastoreHelper;
import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.core.query.QuerySort;
import com.holonplatform.multitenant.billing.UsageRecord;
import com.holonplatform.multitenant.billing.UsageRecordProperties;
import com.holonplatform.multitenant.billing.UsageRecordStatus;
import com.holonplatform.multitenant.config.TenantCoreBeanPropertyFix;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Holon Datastore helper for metered usage records.
 *
 * <p>All range queries are half-open ({@code from} inclusive, {@code to} exclusive) so adjacent
 * billing periods never double-count a record that lands exactly on a boundary. State changes
 * are guarded bulk updates using typed properties — see
 * {@link InvoiceDatastoreHelper#markPaid} for why by-name setters would bind a String Hibernate
 * rejects against the enum column.
 */
public class UsageRecordDatastoreHelper {

    private final BeanDatastoreHelper<UsageRecord> helper;

    public UsageRecordDatastoreHelper(Datastore datastore) {
        Objects.requireNonNull(datastore, "datastore must not be null");
        TenantCoreBeanPropertyFix.ensureRegistered();
        this.helper = BeanDatastoreHelper.of(datastore, UsageRecord.class);
    }

    public UsageRecord insert(UsageRecord record) {
        Objects.requireNonNull(record, "record must not be null");
        return helper.insert(record).getResult().orElse(record);
    }

    public Optional<UsageRecord> findById(String usageId) {
        Objects.requireNonNull(usageId, "usageId must not be null");
        try (Stream<UsageRecord> results = helper.findTop(1,
                QueryFilter.eq(UsageRecordProperties.USAGE_ID, usageId)
                        .and(QueryFilter.eq(UsageRecordProperties.TENANT_ID,
                                BillingTenantScope.requireCurrentTenantId("read a usage record"))))) {
            return results.findFirst();
        }
    }

    /**
     * Finds the record previously stored under a tenant-scoped idempotency key, if any.
     */
    public Optional<UsageRecord> findByIdempotencyKey(String tenantId, String idempotencyKey) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey must not be null");
        try (Stream<UsageRecord> results = helper.findTop(1,
                QueryFilter.eq(UsageRecordProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(UsageRecordProperties.IDEMPOTENCY_KEY, idempotencyKey)))) {
            return results.findFirst();
        }
    }

    /**
     * Returns a page of {@link UsageRecordStatus#RECORDED} usage in {@code [from, to)}, oldest
     * first, with pagination applied in the query.
     */
    public List<UsageRecord> findRecordedByRange(String tenantId, Instant from, Instant to,
            int offset, int limit) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(from, "from must not be null");
        Objects.requireNonNull(to, "to must not be null");
        try (Stream<UsageRecord> results = helper.findSlice(limit, offset,
                QueryFilter.eq(UsageRecordProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(UsageRecordProperties.STATUS, UsageRecordStatus.RECORDED))
                        .and(QueryFilter.goe(UsageRecordProperties.OCCURRED_AT, from))
                        .and(QueryFilter.lt(UsageRecordProperties.OCCURRED_AT, to)),
                // findSlice takes a single QuerySort; the tie-break on USAGE_ID keeps paging
                // deterministic when several records share an OCCURRED_AT timestamp.
                QuerySort.of(UsageRecordProperties.OCCURRED_AT.asc(),
                        UsageRecordProperties.USAGE_ID.asc()))) {
            return results.toList();
        }
    }

    /**
     * Returns a page of all usage records (any status) of a tenant in {@code [from, to)}, oldest
     * first, with pagination applied in the query.
     */
    public List<UsageRecord> findByRange(String tenantId, Instant from, Instant to, int offset, int limit) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(from, "from must not be null");
        Objects.requireNonNull(to, "to must not be null");
        try (Stream<UsageRecord> results = helper.findSlice(limit, offset,
                QueryFilter.eq(UsageRecordProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.goe(UsageRecordProperties.OCCURRED_AT, from))
                        .and(QueryFilter.lt(UsageRecordProperties.OCCURRED_AT, to)),
                // findSlice takes a single QuerySort; the tie-break on USAGE_ID keeps paging
                // deterministic when several records share an OCCURRED_AT timestamp.
                QuerySort.of(UsageRecordProperties.OCCURRED_AT.asc(),
                        UsageRecordProperties.USAGE_ID.asc()))) {
            return results.toList();
        }
    }

    public long countByRange(String tenantId, Instant from, Instant to) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(from, "from must not be null");
        Objects.requireNonNull(to, "to must not be null");
        return helper.count(QueryFilter.eq(UsageRecordProperties.TENANT_ID, tenantId)
                .and(QueryFilter.goe(UsageRecordProperties.OCCURRED_AT, from))
                .and(QueryFilter.lt(UsageRecordProperties.OCCURRED_AT, to)));
    }

    public long countRecordedByRange(String tenantId, Instant from, Instant to) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(from, "from must not be null");
        Objects.requireNonNull(to, "to must not be null");
        return helper.count(QueryFilter.eq(UsageRecordProperties.TENANT_ID, tenantId)
                .and(QueryFilter.eq(UsageRecordProperties.STATUS, UsageRecordStatus.RECORDED))
                .and(QueryFilter.goe(UsageRecordProperties.OCCURRED_AT, from))
                .and(QueryFilter.lt(UsageRecordProperties.OCCURRED_AT, to)));
    }

    /**
     * Returns a page of already-invoiced records for a tenant, used by reconciliation to check
     * that every {@code invoiceId} they point at still exists.
     */
    public List<UsageRecord> findInvoiced(String tenantId, int offset, int limit) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        try (Stream<UsageRecord> results = helper.findSlice(limit, offset,
                QueryFilter.eq(UsageRecordProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(UsageRecordProperties.STATUS, UsageRecordStatus.INVOICED)),
                UsageRecordProperties.OCCURRED_AT.asc())) {
            return results.toList();
        }
    }

    /**
     * Marks every RECORDED record of the tenant in {@code [from, to)} as INVOICED.
     *
     * <p>The filter carries {@code status = RECORDED}, so two concurrent invoicing runs cannot
     * both claim the same records: the second update affects fewer rows than it read, which the
     * caller treats as a concurrency failure and rolls back.
     *
     * @return the number of rows updated
     */
    public long markInvoiced(String tenantId, Instant from, Instant to, String invoiceId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(from, "from must not be null");
        Objects.requireNonNull(to, "to must not be null");
        Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        return helper.bulkUpdate(
                        QueryFilter.eq(UsageRecordProperties.TENANT_ID, tenantId)
                                .and(QueryFilter.eq(UsageRecordProperties.STATUS, UsageRecordStatus.RECORDED))
                                .and(QueryFilter.goe(UsageRecordProperties.OCCURRED_AT, from))
                                .and(QueryFilter.lt(UsageRecordProperties.OCCURRED_AT, to)))
                .set(UsageRecordProperties.STATUS, UsageRecordStatus.INVOICED)
                .set(UsageRecordProperties.INVOICE_ID, invoiceId)
                .execute()
                .getAffectedCount();
    }

    /**
     * Reverts a single INVOICED record back to RECORDED (guarded on its current status), used
     * by reconciliation when the invoice it points at no longer exists. The stale
     * {@code invoiceId} is overwritten when the record is invoiced again.
     */
    public long resetToRecorded(String tenantId, String usageId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(usageId, "usageId must not be null");
        return helper.bulkUpdate(
                        QueryFilter.eq(UsageRecordProperties.TENANT_ID, tenantId)
                                .and(QueryFilter.eq(UsageRecordProperties.USAGE_ID, usageId))
                                .and(QueryFilter.eq(UsageRecordProperties.STATUS, UsageRecordStatus.INVOICED)))
                .set(UsageRecordProperties.STATUS, UsageRecordStatus.RECORDED)
                .execute()
                .getAffectedCount();
    }

    public long deleteByTenantId(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return helper.bulkDelete(QueryFilter.eq(UsageRecordProperties.TENANT_ID, tenantId))
                .getAffectedCount();
    }
}

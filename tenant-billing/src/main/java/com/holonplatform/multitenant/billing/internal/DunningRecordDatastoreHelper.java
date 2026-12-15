package com.holonplatform.multitenant.billing.internal;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.core.datastore.beans.BeanBulkUpdate;
import com.holonplatform.core.datastore.beans.BeanDatastoreHelper;
import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.multitenant.billing.DunningRecord;
import com.holonplatform.multitenant.billing.DunningRecordProperties;
import com.holonplatform.multitenant.config.TenantCoreBeanPropertyFix;

import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Holon Datastore helper for the per-tenant dunning case.
 *
 * <p>{@link #transition(DunningRecord, DunningRecord)} is a compare-and-set on
 * {@code (state, attempts)}: a dunning job that read a stale case loses the race and fails
 * loudly instead of applying the same retry or suspension twice.
 */
public class DunningRecordDatastoreHelper {

    private final BeanDatastoreHelper<DunningRecord> helper;

    public DunningRecordDatastoreHelper(Datastore datastore) {
        Objects.requireNonNull(datastore, "datastore must not be null");
        TenantCoreBeanPropertyFix.ensureRegistered();
        this.helper = BeanDatastoreHelper.of(datastore, DunningRecord.class);
    }

    public DunningRecord insert(DunningRecord record) {
        Objects.requireNonNull(record, "record must not be null");
        return helper.insert(record).getResult().orElse(record);
    }

    public Optional<DunningRecord> findByTenantId(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        try (Stream<DunningRecord> results = helper.findTop(1,
                QueryFilter.eq(DunningRecordProperties.TENANT_ID, tenantId))) {
            return results.findFirst();
        }
    }

    /**
     * Compare-and-set update of a dunning case.
     *
     * @return affected rows — {@code 0} when state or attempts changed underneath
     */
    public long transition(DunningRecord current, DunningRecord desired) {
        Objects.requireNonNull(current, "current must not be null");
        Objects.requireNonNull(desired, "desired must not be null");
        BeanBulkUpdate<DunningRecord> update = helper.bulkUpdate(
                QueryFilter.eq(DunningRecordProperties.TENANT_ID, current.tenantId())
                        .and(QueryFilter.eq(DunningRecordProperties.STATE, current.state()))
                        .and(QueryFilter.eq(DunningRecordProperties.ATTEMPTS,
                                Integer.valueOf(current.attempts()))));
        if (desired.invoiceId() != null) {
            update.set(DunningRecordProperties.INVOICE_ID, desired.invoiceId());
        }
        update.set(DunningRecordProperties.STATE, desired.state());
        update.set(DunningRecordProperties.ATTEMPTS, Integer.valueOf(desired.attempts()));
        if (desired.nextActionAt() != null) {
            update.set(DunningRecordProperties.NEXT_ACTION_AT, desired.nextActionAt());
        }
        if (desired.graceEndsAt() != null) {
            update.set(DunningRecordProperties.GRACE_ENDS_AT, desired.graceEndsAt());
        }
        update.set(DunningRecordProperties.STARTED_AT, desired.startedAt());
        update.set(DunningRecordProperties.UPDATED_AT, desired.updatedAt());
        if (desired.suspendedAt() != null) {
            update.set(DunningRecordProperties.SUSPENDED_AT, desired.suspendedAt());
        }
        if (desired.resolvedAt() != null) {
            update.set(DunningRecordProperties.RESOLVED_AT, desired.resolvedAt());
        }
        if (desired.lastFailureReason() != null) {
            update.set(DunningRecordProperties.LAST_FAILURE_REASON, desired.lastFailureReason());
        }
        return update.execute().getAffectedCount();
    }

    public long deleteByTenantId(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return helper.bulkDelete(QueryFilter.eq(DunningRecordProperties.TENANT_ID, tenantId))
                .getAffectedCount();
    }
}

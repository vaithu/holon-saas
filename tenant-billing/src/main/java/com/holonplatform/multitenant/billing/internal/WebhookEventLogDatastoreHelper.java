package com.holonplatform.multitenant.billing.internal;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.core.datastore.beans.BeanDatastoreHelper;
import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.multitenant.billing.WebhookEventLog;
import com.holonplatform.multitenant.billing.WebhookEventLogProperties;
import com.holonplatform.multitenant.billing.WebhookEventStatus;
import com.holonplatform.multitenant.config.TenantCoreBeanPropertyFix;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Holon Datastore helper for the webhook dedup/event log table.
 *
 * <p>Persisted in the tenant schema because it is tenant billing data; the webhook service binds
 * the tenant from the verified event before calling any method here.
 */
public class WebhookEventLogDatastoreHelper {

    private final BeanDatastoreHelper<WebhookEventLog> helper;

    public WebhookEventLogDatastoreHelper(Datastore datastore) {
        Objects.requireNonNull(datastore, "datastore must not be null");
        TenantCoreBeanPropertyFix.ensureRegistered();
        this.helper = BeanDatastoreHelper.of(datastore, WebhookEventLog.class);
    }

    /**
     * Inserts the dedup record, returning {@code false} when the same
     * {@code (providerId, eventId)} was already recorded.
     *
     * <p>This is the concurrency barrier: two simultaneous deliveries of one event race on the
     * primary key/unique index and exactly one insert succeeds; the loser is a duplicate.
     *
     * @param eventLog the row to insert; must not be null
     * @return {@code true} when inserted, {@code false} when it already existed
     */
    public boolean insertIfAbsent(WebhookEventLog eventLog) {
        Objects.requireNonNull(eventLog, "eventLog must not be null");
        try {
            helper.insert(eventLog);
            return true;
        } catch (RuntimeException ex) {
            if (DatastoreConstraintUtils.isConstraintViolation(ex)) {
                return false;
            }
            throw ex;
        }
    }

    public Optional<WebhookEventLog> findByEventLogId(String eventLogId) {
        Objects.requireNonNull(eventLogId, "eventLogId must not be null");
        try (Stream<WebhookEventLog> results = helper.findTop(1,
                QueryFilter.eq(WebhookEventLogProperties.EVENT_LOG_ID, eventLogId)
                        .and(QueryFilter.eq(WebhookEventLogProperties.TENANT_ID,
                                BillingTenantScope.requireCurrentTenantId("read a webhook event log row"))))) {
            return results.findFirst();
        }
    }

    public Optional<WebhookEventLog> findByProviderAndEventId(String providerId, String eventId) {
        Objects.requireNonNull(providerId, "providerId must not be null");
        Objects.requireNonNull(eventId, "eventId must not be null");
        try (Stream<WebhookEventLog> results = helper.findTop(1,
                QueryFilter.eq(WebhookEventLogProperties.PROVIDER_ID, providerId)
                        .and(QueryFilter.eq(WebhookEventLogProperties.EVENT_ID, eventId))
                        // Two tenants can legitimately receive the same provider event id, which is
                        // why the unique index is tenant-scoped; the lookup must match it.
                        .and(QueryFilter.eq(WebhookEventLogProperties.TENANT_ID,
                                BillingTenantScope.requireCurrentTenantId("look a webhook event up"))))) {
            return results.findFirst();
        }
    }

    /**
     * Returns the newest {@code occurredAt} among already-applied events for the same tenant
     * and resource, excluding the event being processed.
     *
     * <p>Used to recognise an out-of-order delivery. Excluding the caller's own just-inserted
     * row is essential: otherwise a single event would always see itself and be classified as
     * stale.
     *
     * @param tenantId          tenant
     * @param resourceId        invoice or subscription resource id
     * @param excludeEventLogId the current event's log id
     * @return the latest processed occurrence time, or {@code null} when none
     */
    public Instant findLatestProcessedOccurredAt(String tenantId, String resourceId, String excludeEventLogId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(resourceId, "resourceId must not be null");
        Objects.requireNonNull(excludeEventLogId, "excludeEventLogId must not be null");
        try (Stream<WebhookEventLog> results = helper.findTop(1,
                QueryFilter.eq(WebhookEventLogProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(WebhookEventLogProperties.RESOURCE_ID, resourceId))
                        .and(QueryFilter.eq(WebhookEventLogProperties.STATUS, WebhookEventStatus.PROCESSED))
                        .and(QueryFilter.neq(WebhookEventLogProperties.EVENT_LOG_ID, excludeEventLogId)),
                WebhookEventLogProperties.OCCURRED_AT.desc())) {
            return results.findFirst().map(WebhookEventLog::getOccurredAt).orElse(null);
        }
    }

    /**
     * Updates the log row's status and processed timestamp using typed properties (the status
     * field is an {@code @Enumerated} enum).
     */
    public long markStatus(String eventLogId, WebhookEventStatus status, Instant processedAt) {
        Objects.requireNonNull(eventLogId, "eventLogId must not be null");
        Objects.requireNonNull(status, "status must not be null");
        var update = helper.bulkUpdate(QueryFilter.eq(WebhookEventLogProperties.EVENT_LOG_ID, eventLogId)
                .and(QueryFilter.eq(WebhookEventLogProperties.TENANT_ID,
                        BillingTenantScope.requireCurrentTenantId("update a webhook event log row"))));
        update.set(WebhookEventLogProperties.STATUS, status);
        if (processedAt != null) {
            update.set(WebhookEventLogProperties.PROCESSED_AT, processedAt);
        }
        return update.execute().getAffectedCount();
    }

    public long deleteById(String eventLogId) {
        Objects.requireNonNull(eventLogId, "eventLogId must not be null");
        return helper.bulkDelete(QueryFilter.eq(WebhookEventLogProperties.EVENT_LOG_ID, eventLogId)
                        .and(QueryFilter.eq(WebhookEventLogProperties.TENANT_ID,
                                BillingTenantScope.requireCurrentTenantId("delete a webhook event log row"))))
                .getAffectedCount();
    }

    public long deleteByTenantId(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return helper.bulkDelete(QueryFilter.eq(WebhookEventLogProperties.TENANT_ID, tenantId))
                .getAffectedCount();
    }
}

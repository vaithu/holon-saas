package com.holonplatform.multitenant.billing.internal;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.core.datastore.beans.BeanBulkUpdate;
import com.holonplatform.core.datastore.beans.BeanDatastoreHelper;
import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.multitenant.billing.Subscription;
import com.holonplatform.multitenant.billing.SubscriptionProperties;
import com.holonplatform.multitenant.billing.SubscriptionStatus;
import com.holonplatform.multitenant.config.TenantCoreBeanPropertyFix;
import org.springframework.data.domain.Pageable;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Holon Datastore-based helper for {@link Subscription} persistence.
 *
 * <p>Wraps Holon's BeanDatastoreHelper for type-safe query operations on subscription management.
 *
 * <p>Registered explicitly as a {@code @Bean} by
 * {@link com.holonplatform.multitenant.billing.config.TenantBillingAutoConfiguration} rather
 * than {@code @Component}-scanned — this class lives in an internal package outside any
 * consuming application's own base package, so component-scanning would never find it.
 *
 * <h2>Writes are guarded</h2>
 * <p>{@link #save(Subscription)} is an unconditional upsert and can therefore overwrite a
 * concurrent change made from a stale read. Status and plan changes go through
 * {@link #transition(Subscription, Subscription)} instead, which is a compare-and-set: the
 * {@code UPDATE} only matches while the stored row still has the status the caller read.
 */
public class SubscriptionDatastoreHelper {

    private final BeanDatastoreHelper<Subscription> helper;

    public SubscriptionDatastoreHelper(Datastore datastore) {
        Objects.requireNonNull(datastore, "datastore must not be null");
        // Register the exclusion rule before Holon caches this entity's PropertySet, so
        // computed getters (e.g. Subscription#isTrialing()/isAccessible()) never leak into HQL.
        TenantCoreBeanPropertyFix.ensureRegistered();
        this.helper = BeanDatastoreHelper.of(datastore, Subscription.class);
    }

    /**
     * Insert a brand-new subscription.
     *
     * <p>Fails with a duplicate-key error when the tenant already has a subscription — which is
     * the point: {@code save} used to be an unconditional upsert, so a second writer could
     * silently overwrite the first one's row.
     *
     * @param subscription the subscription to insert; must not be null
     * @return the stored subscription
     */
    public Subscription insert(Subscription subscription) {
        Objects.requireNonNull(subscription, "subscription must not be null");
        return helper.insert(subscription).getResult().orElse(subscription);
    }

    /**
     * Unconditional upsert.
     *
     * @deprecated can overwrite a concurrent change made from a stale read; use
     *             {@link #insert(Subscription)} for new subscriptions and
     *             {@link #transition(Subscription, Subscription)} for state changes.
     */
    @Deprecated
    public Subscription save(Subscription subscription) {
        Objects.requireNonNull(subscription, "subscription must not be null");
        // Deliberately BeanDatastoreHelper#save (upsert), NOT #insert — the same bug and fix
        // documented on TenantUserDatastoreHelper#save. createSubscription() passes a
        // brand-new Subscription (insert is correct), but changePlan()/cancel()/expire() all
        // first load the EXISTING subscription, derive a mutated copy and call this same
        // method; #insert() on an already-persisted row fails with a duplicate-key violation
        // ("Detached entity passed to persist"), so every plan change, cancellation and
        // expiry would fail at runtime.
        return helper.save(subscription).getResult().orElse(subscription);
    }

    /**
     * Compare-and-set a subscription's plan, status and cancellation timestamp.
     *
     * <p>The generated {@code UPDATE} is filtered on the tenant id <em>and</em> on the status
     * the caller read ({@code current.status()}):
     * <ul>
     *   <li>affected count {@code 1} — the row was still in the expected state and is now in
     *       the desired one;</li>
     *   <li>affected count {@code 0} — someone else changed (or deleted) the subscription in
     *       between, so the caller's derived copy is stale and must not be written.</li>
     * </ul>
     *
     * @param current the row as read by the caller (must not be null)
     * @param desired the row to write (must not be null)
     * @return the number of rows updated — {@code 0} when the guard did not match
     */
    public long transition(Subscription current, Subscription desired) {
        Objects.requireNonNull(current, "current must not be null");
        Objects.requireNonNull(desired, "desired must not be null");

        BeanBulkUpdate<Subscription> update = helper.bulkUpdate(
                QueryFilter.eq(SubscriptionProperties.TENANT_ID, current.tenantId())
                        .and(QueryFilter.eq(SubscriptionProperties.STATUS, current.status())));
        // Typed properties, never set("name", value): the by-name overload binds the value as a
        // String, and Hibernate rejects a String argument against an @Enumerated field with
        // QueryArgumentException ("argument [FREE] is not assignable to TenantPlan").
        update.set(SubscriptionProperties.PLAN, desired.plan());
        update.set(SubscriptionProperties.STATUS, desired.status());
        if (desired.cancelledAt() != null) {
            update.set(SubscriptionProperties.CANCELLED_AT, desired.cancelledAt());
        }
        if (desired.periodEnd() != null) {
            update.set(SubscriptionProperties.PERIOD_END, desired.periodEnd());
        }
        if (desired.trialEnd() != null) {
            update.set(SubscriptionProperties.TRIAL_END, desired.trialEnd());
        }
        if (desired.externalRef() != null) {
            update.set(SubscriptionProperties.EXTERNAL_REF, desired.externalRef());
        }
        return update.execute().getAffectedCount();
    }

    /**
     * Compare-and-set a renewal: moves the billing period forward and sets the status.
     *
     * <p>The update is filtered on the tenant id, the status the caller read <em>and</em> the
     * period end the caller read, so a renewal computed from a stale subscription cannot skip or
     * overwrite a concurrent change. Requires a non-null current {@code periodEnd} — an
     * open-ended subscription has no cycle to renew, and treating {@code NULL = NULL} as a CAS
     * guard would be unsafe.
     *
     * @param current        the row as read by the caller
     * @param newPeriodStart new period start
     * @param newPeriodEnd   new period end
     * @param newStatus      status to write alongside the period
     * @return the number of rows updated — {@code 0} when the guard did not match
     */
    public long updateBillingPeriod(Subscription current, Instant newPeriodStart, Instant newPeriodEnd,
            SubscriptionStatus newStatus) {
        Objects.requireNonNull(current, "current must not be null");
        Objects.requireNonNull(newPeriodStart, "newPeriodStart must not be null");
        Objects.requireNonNull(newPeriodEnd, "newPeriodEnd must not be null");
        Objects.requireNonNull(newStatus, "newStatus must not be null");
        if (current.periodEnd() == null) {
            throw new IllegalArgumentException(
                    "Cannot renew subscription for tenant '" + current.tenantId()
                            + "': current periodEnd is null (open-ended subscription)");
        }
        BeanBulkUpdate<Subscription> update = helper.bulkUpdate(
                QueryFilter.eq(SubscriptionProperties.TENANT_ID, current.tenantId())
                        .and(QueryFilter.eq(SubscriptionProperties.STATUS, current.status()))
                        .and(QueryFilter.eq(SubscriptionProperties.PERIOD_END, current.periodEnd())));
        update.set(SubscriptionProperties.PERIOD_START, newPeriodStart);
        update.set(SubscriptionProperties.PERIOD_END, newPeriodEnd);
        update.set(SubscriptionProperties.STATUS, newStatus);
        return update.execute().getAffectedCount();
    }

    public Optional<Subscription> findByTenantId(String tenantId) {
        try (Stream<Subscription> results =
                     helper.findTop(1, QueryFilter.eq(SubscriptionProperties.TENANT_ID, tenantId))) {
            return results.findFirst();
        }
    }

    /** @deprecated loads every matching row; use {@link #findByStatus(SubscriptionStatus, int, int)}. */
    @Deprecated
    public List<Subscription> findByStatus(SubscriptionStatus status) {
        try (Stream<Subscription> results =
                     helper.findAll(QueryFilter.eq(SubscriptionProperties.STATUS, status))) {
            return results.toList();
        }
    }

    /**
     * Find a page of subscriptions in the given status.
     *
     * @param status the status filter; must not be null
     * @param offset zero-based start index
     * @param limit  maximum rows
     * @return the requested page, never null
     */
    public List<Subscription> findByStatus(SubscriptionStatus status, int offset, int limit) {
        try (Stream<Subscription> results = helper.findSlice(limit, offset,
                QueryFilter.eq(SubscriptionProperties.STATUS, status),
                SubscriptionProperties.TENANT_ID.asc())) {
            return results.toList();
        }
    }

    public List<Subscription> findByStatusWithPagination(SubscriptionStatus status, Pageable pageable) {
        Objects.requireNonNull(pageable, "pageable must not be null");
        try (Stream<Subscription> results = helper.findPage(pageable.getPageNumber(),
                pageable.getPageSize(), SubscriptionProperties.STATUS.eq(status))) {
            return results.toList();
        }
    }

    public long countByStatus(SubscriptionStatus status) {
        return helper.count(QueryFilter.eq(SubscriptionProperties.STATUS, status));
    }

    /**
     * Delete every subscription of a tenant in one bulk statement.
     *
     * @param tenantId the tenant; must not be null
     * @return the number of rows deleted
     */
    public long deleteByTenantId(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return helper.bulkDelete(QueryFilter.eq(SubscriptionProperties.TENANT_ID, tenantId))
                .getAffectedCount();
    }
}

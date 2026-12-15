package com.holonplatform.multitenant.quotas;

/**
 * Shared, atomic store for quota usage counters — the piece that makes quota enforcement safe
 * across several application instances.
 *
 * <h2>What it adds</h2>
 * <p>{@code DefaultTenantQuotaService} alone keeps in-flight units in a per-JVM map. That is
 * exact within one instance and useless across several: two instances each admit the last unit
 * against their own copy of the counter, and the tenant ends up over its limit by the number of
 * instances. This store moves the admission decision into a single conditional statement
 * ({@code UPDATE ... SET used_units = used_units + :units WHERE used_units + :units <= :limit}),
 * so the database — not the JVM — decides who gets the last unit.
 *
 * <h2>Semantics</h2>
 * <p>{@code used_units} counts <em>reserved</em> units: a reservation is counted the moment it is
 * admitted and stays counted if it commits; only a release gives it back. That is why
 * {@link #release} exists and there is no matching "commit" call — a committed reservation is
 * indistinguishable from the usage it produced.
 *
 * <h2>Drift</h2>
 * <p>Counters are an admission ledger, not a business count. A crashed instance that never
 * releases leaks one reservation, and usage changed outside the quota service is invisible to the
 * ledger. {@code QuotaReconciliationJob} periodically resets each counter to the authoritative
 * count reported by the {@link QuotaUsageProvider}s.
 *
 * <h2>Fail closed</h2>
 * <p>Every method throws {@link com.holonplatform.multitenant.quotas.exception.QuotaStoreException}
 * when the store cannot be used. Callers must treat that as "not admitted": an unreachable
 * counter must never degrade into "unlimited".
 *
 * @since 1.1.0
 */
public interface QuotaUsageCounterStore {

    /**
     * Returns the stored counter for a tenant and quota key ({@code 0} when absent).
     *
     * @param tenantId the tenant; must not be null
     * @param quotaKey the quota key; must not be null
     * @return the stored usage
     */
    long currentUsage(String tenantId, String quotaKey);

    /**
     * Atomically reserves {@code units} against the counter.
     *
     * <p>If no counter row exists for the pair it is created with {@code seedUsage} first (the
     * count reported by the providers when the ledger is first established), then the reservation
     * is applied. The check-and-increment is a single conditional {@code UPDATE}, so concurrent
     * callers on different instances cannot both take the last unit.
     *
     * @param tenantId   the tenant; must not be null
     * @param quotaKey   the quota key; must not be null
     * @param units      units to reserve; must be positive
     * @param limit      the effective limit for the tenant's plan, or a negative value for
     *                   "unlimited" (the counter is still incremented, so reconciliation and
     *                   metrics see the usage)
     * @param seedUsage  usage to initialise an absent counter with
     * @return {@code true} when admitted, {@code false} when the limit would be exceeded
     */
    boolean tryReserve(String tenantId, String quotaKey, long units, long limit, long seedUsage);

    /**
     * Gives back reserved units that will never be committed. Never drives the counter below
     * zero.
     *
     * @param tenantId the tenant; must not be null
     * @param quotaKey the quota key; must not be null
     * @param units    units to release
     */
    void release(String tenantId, String quotaKey, long units);

    /**
     * Overwrites the counter with an authoritative value (drift repair).
     *
     * @param tenantId    the tenant; must not be null
     * @param quotaKey    the quota key; must not be null
     * @param actualUsage the count reported by the providers
     */
    void resetUsage(String tenantId, String quotaKey, long actualUsage);

    /**
     * Probes the backing store. Used by the Actuator health indicator; must never throw.
     *
     * @return {@code true} when the store answered
     */
    boolean isReachable();
}

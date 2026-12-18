package com.holonplatform.multitenant.quotas.internal;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.quotas.*;
import com.holonplatform.multitenant.quotas.exception.QuotaConfigurationException;
import com.holonplatform.multitenant.quotas.exception.QuotaExceededException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * Default {@link TenantQuotaService} implementation.
 *
 * <p>Quota definitions are held in memory (registered at startup via {@link #registerQuota}).
 * Current usage is resolved by delegating to registered {@link QuotaUsageProvider} beans.
 *
 * <h2>Fail closed</h2>
 * <p>A quota check that cannot be answered is a misconfiguration, not a licence to skip
 * enforcement. Unless the {@link QuotaEnforcementPolicy} says otherwise, this implementation
 * raises {@link QuotaConfigurationException} when:
 * <ul>
 *   <li>no {@link QuotaDefinition} is registered for the requested key,</li>
 *   <li>the tenant's plan has no limit configured in that definition (an explicit {@code -1}
 *       still means "unlimited"),</li>
 *   <li>no tenant is bound to {@link TenantContext}, or the bound tenant is not the tenant the
 *       check was made for.</li>
 * </ul>
 *
 * <h2>Atomic reservation</h2>
 * <p>{@link #reserve(String, QuotaKey, long)} counts in-flight units in addition to the stored
 * usage, so concurrent callers cannot all pass at limit-1: the per-key reservation counter is
 * updated atomically with the check. {@link QuotaReservation#commit()} drops the pending units
 * and evicts the cached usage so the next check sees the write; {@link QuotaReservation#release()}
 * simply drops the pending units. The counter is per application instance.
 *
 * <p>Admission never reads the usage cache: when a {@link QuotaUsageCounterStore} is configured
 * the database's conditional UPDATE is the arbiter (seeded from the live provider count, not the
 * cache), and without one admission reads the live provider count. A warm but stale read cache
 * therefore cannot authorise a unit beyond the limit.
 *
 * <h2>Usage cache (performance at 10k users)</h2>
 * <p>{@code @EnforceQuota} intercepts annotated methods on every call. Without caching, each
 * intercept triggers a {@code SELECT COUNT(*)} against the tenant DB. A short-lived cache
 * (default: {@value #DEFAULT_CACHE_TTL_MS} ms) dramatically reduces that load. The cache is a
 * bounded Caffeine cache with a write expiry ({@value #DEFAULT_CACHE_MAX_SIZE} entries,
 * {@code expireAfterWrite}), so the entries of a deleted tenant or an obsolete quota key are
 * reclaimed instead of accumulating forever in a plain map.
 *
 * <p>The cache serves read-only/reporting paths ({@link #checkQuota}, {@link #getRemaining},
 * {@link #getAllQuotas}) only — it is never consulted by admission. It is explicitly invalidated
 * via {@link #invalidateUsageCache(String, QuotaKey)} whenever the quota service itself records a
 * change (a committed reservation). Downstream code that mutates quota-counted resources outside
 * {@code @EnforceQuota} should call it too.
 */
public class DefaultTenantQuotaService implements TenantQuotaService {

    private static final Logger log = LoggerFactory.getLogger(DefaultTenantQuotaService.class);

    /** Default cache time-to-live in milliseconds (30 seconds). */
    public static final long DEFAULT_CACHE_TTL_MS = 30_000L;

    /** Default maximum number of cached usage counts. */
    public static final long DEFAULT_CACHE_MAX_SIZE = 10_000L;

    // ── Quota definitions ─────────────────────────────────────────────────────

    /** quotaKey.key() → QuotaDefinition */
    private final Map<String, QuotaDefinition> definitions = new ConcurrentHashMap<>();

    /** Providers indexed by supported quota key for O(1) lookup. Built lazily. */
    private final Map<String, QuotaUsageProvider> providerIndex = new ConcurrentHashMap<>();
    private final List<QuotaUsageProvider> usageProviders;

    // ── Usage cache ───────────────────────────────────────────────────────────

    /** cacheKey = "{tenantId}:{quotaKey}" → usage, bounded and expiring. */
    private final Cache<String, Long> usageCache;

    /**
     * In-flight reserved units per cache key. Entries are removed when they return to zero, so
     * an idle tenant occupies nothing.
     */
    private final ConcurrentHashMap<String, AtomicLong> pendingUnits = new ConcurrentHashMap<>();

    private final boolean cacheEnabled;
    private final long cacheTtlMs;
    private final QuotaEnforcementPolicy policy;

    /**
     * Shared admission ledger, or {@code null} for the single-instance behaviour (in-JVM pending
     * units only). See {@link QuotaUsageCounterStore} for what it buys: the admission decision
     * becomes one conditional UPDATE, which is the only way two instances cannot both admit the
     * last unit.
     */
    private final QuotaUsageCounterStore counterStore;

    /** Observation hook; no-op unless the auto-configuration supplies a Micrometer recorder. */
    private final QuotaMetricsRecorder metricsRecorder;

    /** Creates a service with the default 30-second usage cache and the strict policy. */
    public DefaultTenantQuotaService(List<QuotaUsageProvider> usageProviders) {
        this(usageProviders, true, DEFAULT_CACHE_TTL_MS, QuotaEnforcementPolicy.strict());
    }

    /**
     * Creates a service with explicit cache configuration and the strict policy.
     *
     * @param usageProviders providers that compute live counts
     * @param cacheEnabled   {@code false} for strict per-call enforcement
     * @param cacheTtlMs     cache time-to-live in milliseconds (ignored when disabled)
     */
    public DefaultTenantQuotaService(List<QuotaUsageProvider> usageProviders,
                                     boolean cacheEnabled,
                                     long cacheTtlMs) {
        this(usageProviders, cacheEnabled, cacheTtlMs, QuotaEnforcementPolicy.strict());
    }

    /**
     * Creates a service with explicit cache configuration and enforcement policy.
     *
     * @param usageProviders providers that compute live counts
     * @param cacheEnabled   {@code false} for strict per-call enforcement
     * @param cacheTtlMs     cache time-to-live in milliseconds (ignored when disabled)
     * @param policy         what to do when a check cannot be answered; {@code null} means strict
     */
    public DefaultTenantQuotaService(List<QuotaUsageProvider> usageProviders,
                                     boolean cacheEnabled,
                                     long cacheTtlMs,
                                     QuotaEnforcementPolicy policy) {
        this(usageProviders, cacheEnabled, cacheTtlMs, policy, null, QuotaMetricsRecorder.noop());
    }

    /**
     * Creates a service with explicit cache configuration, enforcement policy, shared usage
     * counter store and metrics hook.
     *
     * @param usageProviders  providers that compute live counts
     * @param cacheEnabled    {@code false} for strict per-call enforcement
     * @param cacheTtlMs      cache time-to-live in milliseconds (ignored when disabled)
     * @param policy          what to do when a check cannot be answered; {@code null} means strict
     * @param counterStore    shared atomic usage counters, or {@code null} to reserve against
     *                        this JVM's in-flight units only (single-instance mode)
     * @param metricsRecorder observation hook; {@code null} means no metrics
     */
    public DefaultTenantQuotaService(List<QuotaUsageProvider> usageProviders,
                                     boolean cacheEnabled,
                                     long cacheTtlMs,
                                     QuotaEnforcementPolicy policy,
                                     QuotaUsageCounterStore counterStore,
                                     QuotaMetricsRecorder metricsRecorder) {
        this.usageProviders = usageProviders != null ? List.copyOf(usageProviders) : List.of();
        this.cacheEnabled   = cacheEnabled;
        this.cacheTtlMs     = cacheTtlMs;
        this.policy         = policy != null ? policy : QuotaEnforcementPolicy.strict();
        this.counterStore   = counterStore;
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : QuotaMetricsRecorder.noop();
        this.usageCache     = Caffeine.newBuilder()
                .maximumSize(DEFAULT_CACHE_MAX_SIZE)
                .expireAfterWrite(Math.max(1L, cacheTtlMs), TimeUnit.MILLISECONDS)
                .build();
    }

    @Override
    public void registerQuota(QuotaDefinition definition) {
        Objects.requireNonNull(definition, "definition must not be null");
        definitions.put(definition.key().key(), definition);
        log.debug("Registered quota definition: key='{}' limits={}", definition.key().key(), definition.limits());
    }

    @Override
    public QuotaCheckResult checkQuota(String tenantId, QuotaKey key) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(key,      "key must not be null");

        QuotaDefinition def = definitions.get(key.key());
        if (def == null) {
            if (policy.failOnUnknownDefinition()) {
                throw unknownDefinition(key.key());
            }
            log.warn("No quota definition for '{}' — treating as unlimited "
                    + "(holon.tenant.quotas.fail-on-unknown-definition=false)", key.key());
            return QuotaCheckResult.unlimited(key, 0L);
        }

        TenantDetails tenant = requireTenant(tenantId, key.key());
        if (tenant == null) {
            return QuotaCheckResult.unlimited(key, 0L);
        }
        long limit = requireLimit(def, tenant.plan());

        long usage = resolveUsageCached(tenantId, key) + inFlightUnits(tenantId, key);
        if (limit == -1L) {
            return QuotaCheckResult.unlimited(key, usage);
        }
        return QuotaCheckResult.of(key, limit, usage);
    }

    @Override
    public QuotaCheckResult checkQuota(String tenantId, String quotaKeyString) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(quotaKeyString, "quotaKeyString must not be null");

        QuotaDefinition def = definitions.get(quotaKeyString);
        if (def == null) {
            if (policy.failOnUnknownDefinition()) {
                throw new QuotaConfigurationException(quotaKeyString,
                        "No quota definition is registered for key '" + quotaKeyString
                                + "'; register one with TenantQuotaService.registerQuota(...) "
                                + "or set holon.tenant.quotas.fail-on-unknown-definition=false");
            }
            log.warn("No quota definition for '{}' — treating as unlimited "
                    + "(holon.tenant.quotas.fail-on-unknown-definition=false)", quotaKeyString);
            return QuotaCheckResult.unlimited(anonymousKey(quotaKeyString), 0L);
        }
        return checkQuota(tenantId, def.key());
    }

    // ── Reservation ───────────────────────────────────────────────────────────

    /**
     * Atomically reserves {@code units} of the quota: the current usage plus the units already
     * in flight plus the requested units must fit within the limit.
     *
     * @throws QuotaExceededException   when the limit would be exceeded
     * @throws QuotaConfigurationException when the quota cannot be evaluated and the policy fails closed
     */
    @Override
    public QuotaReservation reserve(String tenantId, QuotaKey key, long units) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(key, "key must not be null");
        if (units <= 0) {
            throw new IllegalArgumentException("units must be positive");
        }

        QuotaDefinition def = definitions.get(key.key());
        if (def == null) {
            if (policy.failOnUnknownDefinition()) {
                throw unknownDefinition(key.key());
            }
            log.warn("No quota definition for '{}' — reserving nothing for tenant '{}' "
                    + "(holon.tenant.quotas.fail-on-unknown-definition=false)", key.key(), tenantId);
            return QuotaReservation.noop(key, units);
        }

        TenantDetails tenant = requireTenant(tenantId, key.key());
        if (tenant == null) {
            return QuotaReservation.noop(key, units);
        }
        final long limit = requireLimit(def, tenant.plan());

        if (counterStore != null) {
            // Shared ledger: one conditional UPDATE decides admission, so the decision is correct
            // across instances instead of per JVM.
            return reserveWithStore(tenantId, key, units, limit);
        }

        String ck = cacheKey(tenantId, key);
        boolean[] admitted = {false};
        long[] observed = {0L};
        long[] seenUsage = {0L};

        // compute() is atomic per key: the in-flight units of this quota can never be
        // observed or updated by two callers at the same time, and the counter is bumped in
        // the same atomic step that admits the caller. That is what makes this a reservation
        // rather than a check-then-act: with a limit of N, the (N+1)-th concurrent caller
        // sees the units the earlier callers reserved and is refused.
        //
        // The usage itself is read live *inside* the critical section. Reading it outside would
        // leave a window: a caller that counted 0 just before another caller committed would
        // still be admitted. Admission deliberately does not use the read cache, so a stale
        // cached entry can never under-count the used units.
        pendingUnits.compute(ck, (k, pending) -> {
            long inFlight = pending != null ? Math.max(0L, pending.get()) : 0L;
            // Read the live provider count, never the read cache: a warm stale entry would
            // under-count the used units and admit one above the limit. The cache is for
            // read-only/reporting paths only.
            long usage = resolveUsage(tenantId, key);
            seenUsage[0] = usage;
            observed[0] = usage + inFlight;
            if (limit != -1L && usage + inFlight + units > limit) {
                // Not admitted: leave the counter as it was.
                return pending;
            }
            admitted[0] = true;
            AtomicLong counter = pending != null ? pending : new AtomicLong();
            counter.addAndGet(units);
            return counter;
        });

        if (!admitted[0]) {
            recordMetrics(tenantId, key, false, observed[0], limit);
            throw new QuotaExceededException(key, limit, observed[0]);
        }
        recordMetrics(tenantId, key, true, observed[0], limit);
        log.trace("Reserved {} unit(s) of '{}' for tenant '{}' (usage={}, limit={})",
                units, key.key(), tenantId, seenUsage[0], limit);
        return new DefaultQuotaReservation(tenantId, key, units, ck);
    }

    @Override
    public QuotaReservation reserve(String tenantId, String quotaKeyString) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(quotaKeyString, "quotaKeyString must not be null");

        QuotaDefinition def = definitions.get(quotaKeyString);
        if (def == null) {
            // checkQuota applies the unknown-definition policy (throws or returns unlimited)
            QuotaCheckResult result = checkQuota(tenantId, quotaKeyString);
            return QuotaReservation.noop(result.key(), 1L);
        }
        return reserve(tenantId, def.key(), 1L);
    }

    @Override
    public long getLimit(String tenantId, QuotaKey key) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(key, "key must not be null");

        QuotaDefinition def = definitions.get(key.key());
        if (def == null) {
            if (policy.failOnUnknownDefinition()) {
                throw unknownDefinition(key.key());
            }
            return -1L;
        }
        TenantDetails tenant = requireTenant(tenantId, key.key());
        if (tenant == null) {
            return -1L;
        }
        return requireLimit(def, tenant.plan());
    }

    @Override
    public long getRemaining(String tenantId, QuotaKey key) {
        return checkQuota(tenantId, key).remaining();
    }

    @Override
    public Map<String, QuotaCheckResult> getAllQuotas(String tenantId) {
        return definitions.values().stream()
                .collect(Collectors.toUnmodifiableMap(
                        d -> d.key().key(),
                        d -> checkQuota(tenantId, d.key())
                ));
    }

    @Override
    public List<QuotaDefinition> listDefinitions() {
        return List.copyOf(definitions.values());
    }

    // ── Cache management ──────────────────────────────────────────────────────

    /**
     * Explicitly evicts the cached usage count for {@code (tenantId, key)}.
     * Call this after any operation that changes the counted resource
     * (e.g. after successfully creating a contact, invite, etc.) so that the
     * next quota check reflects the new reality immediately.
     */
    @Override
    public void invalidateUsageCache(String tenantId, QuotaKey key) {
        if (key != null) {
            usageCache.invalidate(cacheKey(tenantId, key));
            log.trace("Evicted usage cache for quota '{}' in tenant '{}'", key.key(), tenantId);
        }
    }

    /** Clears all cached usage values for a tenant (e.g. on tenant deletion). */
    @Override
    public void invalidateUsageCacheForTenant(String tenantId) {
        String prefix = tenantId + ":";
        usageCache.asMap().keySet().removeIf(k -> k.startsWith(prefix));
        pendingUnits.keySet().removeIf(k -> k.startsWith(prefix));
        log.debug("Evicted all usage cache entries for tenant '{}'", tenantId);
    }

    // ── Private ───────────────────────────────────────────────────────────────

    /**
     * Returns the current usage, serving from cache when possible.
     *
     * <p>Caffeine's {@code get(key, loader)} already collapses concurrent loads for the same
     * key into a single provider call, so the cache-stampede protection the previous
     * {@code ConcurrentHashMap#compute} implementation provided is kept — while the bounded
     * size and write expiry are new: the old plain map never reclaimed an entry.
     *
     * <p>{@code loader} receives the nullable value; {@code get} skips the loader entirely
     * while an unexpired entry is present.
     */
    private long resolveUsageCached(String tenantId, QuotaKey key) {
        if (!cacheEnabled) {
            return resolveUsage(tenantId, key);
        }
        Long usage = usageCache.get(cacheKey(tenantId, key), k -> {
            long resolved = resolveUsage(tenantId, key);
            log.trace("Usage cache MISS — fetched {} for quota '{}' in tenant '{}'",
                    resolved, key.key(), tenantId);
            return resolved;
        });
        return usage != null ? usage : resolveUsage(tenantId, key);
    }

    private long resolveUsage(String tenantId, QuotaKey key) {
        // O(1) provider lookup via index (built lazily)
        QuotaUsageProvider provider = providerIndex.computeIfAbsent(key.key(), k ->
            usageProviders.stream()
                .filter(p -> p.supports(key))
                .findFirst()
                .orElse(NO_PROVIDER));

        if (provider != NO_PROVIDER) {
            long usage = provider.getCurrentUsage(tenantId, key);
            log.trace("Usage for quota '{}' in tenant '{}': {}", key.key(), tenantId, usage);
            return usage;
        }
        log.debug("No QuotaUsageProvider registered for '{}' — assuming usage=0", key.key());
        return 0L;
    }

    /**
     * Sentinel provider marking "looked up, none registered" so the index never re-scans the
     * provider list on every check. {@code ConcurrentHashMap} does not accept null values.
     */
    private static final QuotaUsageProvider NO_PROVIDER = new QuotaUsageProvider() {
        @Override public boolean supports(QuotaKey key) { return false; }
        @Override public long getCurrentUsage(String tenantId, QuotaKey key) { return 0L; }
    };

    // ── Shared-ledger reservation ─────────────────────────────────────────────

    /**
     * Reserves against the shared counter store.
     *
     * <p>The seed handed to the store is the provider-derived usage, read once when the counter
     * row is first created; from then on the stored counter is the ledger, and the periodic
     * reconciliation job keeps it equal to the provider count.
     */
    private QuotaReservation reserveWithStore(String tenantId, QuotaKey key, long units, long limit) {
        // Seed from the live provider count, never the per-JVM read cache. The seed becomes the
        // counter's initial value in the database, so a stale cached count would initialise the
        // shared ledger too low and let the guarded UPDATE admit units past the real limit.
        long seed = resolveUsage(tenantId, key);
        boolean admitted;
        try {
            admitted = counterStore.tryReserve(tenantId, key.key(), units, limit, seed);
        } catch (RuntimeException e) {
            // Fail closed: an unreachable ledger must never become "unlimited".
            recordMetrics(tenantId, key, false, seed, limit);
            throw e;
        }
        if (!admitted) {
            long observed = observedUsage(tenantId, key, seed);
            recordMetrics(tenantId, key, false, observed, limit);
            throw new QuotaExceededException(key, limit, observed);
        }
        recordMetrics(tenantId, key, true, seed + units, limit);
        log.trace("Reserved {} unit(s) of '{}' for tenant '{}' against the shared counter store "
                + "(limit={})", units, key.key(), tenantId, limit);
        return new StoreBackedQuotaReservation(tenantId, key, units);
    }

    /** Reads the counter for a denial message, falling back to the last known usage. */
    private long observedUsage(String tenantId, QuotaKey key, long fallback) {
        try {
            return counterStore.currentUsage(tenantId, key.key());
        } catch (RuntimeException e) {
            log.debug("Could not read the quota counter for '{}' in tenant '{}': {}",
                    key.key(), tenantId, e.getMessage());
            return fallback;
        }
    }

    private void recordMetrics(String tenantId, QuotaKey key, boolean admitted, long usage, long limit) {
        try {
            metricsRecorder.recordReservation(tenantId, key, admitted, usage, limit);
        } catch (RuntimeException e) {
            // Metrics are an observation aid; they must never change the outcome of a reservation.
            log.warn("Could not record quota metric for '{}' in tenant '{}': {}",
                    key != null ? key.key() : "?", tenantId, e.getMessage());
        }
    }

    private QuotaConfigurationException unknownDefinition(String quotaKey) {
        return new QuotaConfigurationException(quotaKey,
                "No quota definition is registered for key '" + quotaKey
                        + "'; register one with TenantQuotaService.registerQuota(...) "
                        + "or set holon.tenant.quotas.fail-on-unknown-definition=false");
    }

    /**
     * Validates the tenant context: the caller's tenant id must be the bound one and full
     * tenant details (the plan) must be present.
     *
     * @throws com.holonplatform.multitenant.exception.TenantMismatchException when a different
     *         tenant is bound — that is never a configuration question, it is a cross-tenant call
     * @throws QuotaConfigurationException when nothing is bound and the policy fails closed
     * @return the bound tenant details, or {@code null} when the policy allows lenient handling
     */
    private TenantDetails requireTenant(String tenantId, String quotaKey) {
        // Only a *bound* tenant is checked for a match. When nothing is bound the policy below
        // decides (fail closed by default, lenient only when the deployment explicitly opted in
        // with holon.tenant.quotas.fail-on-missing-tenant=false) — calling requireMatchingTenant
        // unconditionally would reject that documented lenient branch before it is reached.
        if (TenantContext.peekTenantId() != null) {
            TenantContext.requireMatchingTenant(tenantId);
        }

        if (TenantContext.peekTenantId() == null) {
            if (policy.failOnMissingTenant()) {
                throw new QuotaConfigurationException(quotaKey,
                        "Cannot evaluate quota '" + quotaKey + "' for tenant '" + tenantId
                                + "': no tenant is bound to the current context. Bind one (or set "
                                + "holon.tenant.quotas.fail-on-missing-tenant=false to treat it as "
                                + "unlimited)");
            }
            log.warn("Tenant '{}' not in TenantContext during quota check for '{}' — treating as "
                    + "unlimited (holon.tenant.quotas.fail-on-missing-tenant=false)",
                    tenantId, quotaKey);
            return null;
        }

        TenantDetails tenant = TenantContext.get().orElse(null);
        if (tenant == null) {
            if (policy.failOnMissingTenant()) {
                throw new QuotaConfigurationException(quotaKey,
                        "Cannot evaluate quota '" + quotaKey + "' for tenant '" + tenantId
                                + "': the tenant context carries no tenant details");
            }
            return null;
        }
        return tenant;
    }

    /**
     * Resolves the limit for the plan, applying the fail-on-missing-plan-limit policy. An
     * explicit {@code -1} is a configured "unlimited"; an absent plan is a misconfiguration.
     */
    private long requireLimit(QuotaDefinition def, com.holonplatform.multitenant.TenantPlan plan) {
        if (!def.hasLimit(plan)) {
            if (policy.failOnMissingPlanLimit()) {
                throw new QuotaConfigurationException(def.key().key(),
                        "Quota '" + def.key().key() + "' has no limit configured for plan " + plan
                                + "; add .limit(plan, n) to the definition (or use -1 for "
                                + "unlimited), or set "
                                + "holon.tenant.quotas.fail-on-missing-plan-limit=false");
            }
            log.warn("Quota '{}' has no limit for plan {} — treating as unlimited",
                    def.key().key(), plan);
            return -1L;
        }
        return def.getLimit(plan);
    }

    /** Current in-flight units for the key, never negative. */
    private long inFlightUnits(String tenantId, QuotaKey key) {
        AtomicLong pending = pendingUnits.get(cacheKey(tenantId, key));
        return pending != null ? Math.max(0L, pending.get()) : 0L;
    }

    private void decrementPending(String cacheKey, long units) {
        pendingUnits.computeIfPresent(cacheKey, (k, counter) -> {
            long remaining = counter.addAndGet(-units);
            // Drop the entry once nothing is in flight, so idle keys take no memory.
            return remaining > 0 ? counter : null;
        });
    }

    private static QuotaKey anonymousKey(String key) {
        return new QuotaKey() {
            @Override public String key()         { return key; }
            @Override public String description() { return key; }
        };
    }

    private static String cacheKey(String tenantId, QuotaKey key) {
        return tenantId + ":" + key.key();
    }

    /**
     * Reservation returned by {@link DefaultTenantQuotaService#reserve(String, QuotaKey, long)}.
     */
    private final class DefaultQuotaReservation implements QuotaReservation {

        private final String tenantId;
        private final QuotaKey key;
        private final long units;
        private final String cacheKey;
        /** True only once {@link #commit()} ran — a released reservation is never "committed". */
        private volatile boolean committed;
        /** True once either {@link #commit()} or {@link #release()} ran; makes both idempotent. */
        private volatile boolean finalized;

        DefaultQuotaReservation(String tenantId, QuotaKey key, long units, String cacheKey) {
            this.tenantId = tenantId;
            this.key = key;
            this.units = units;
            this.cacheKey = cacheKey;
        }

        @Override
        public QuotaKey key() {
            return key;
        }

        @Override
        public long units() {
            return units;
        }

        @Override
        public boolean isCommitted() {
            return committed;
        }

        @Override
        public void commit() {
            if (finalized) {
                return;
            }
            finalized = true;
            committed = true;
            // Evict BEFORE dropping the in-flight unit: a caller that reads between the two
            // steps then sees the fresh usage *and* the still-counted unit (slightly
            // conservative, never an overshoot). The other order has a window in which the
            // cache is stale and the unit is no longer counted — exactly one admission too many.
            invalidateUsageCache(tenantId, key);
            decrementPending(cacheKey, units);
            log.trace("Committed {} unit(s) of '{}' for tenant '{}'", units, key.key(), tenantId);
        }

        @Override
        public void release() {
            if (finalized) {
                return;
            }
            finalized = true;
            decrementPending(cacheKey, units);
            log.trace("Released {} unit(s) of '{}' for tenant '{}'", units, key.key(), tenantId);
        }
    }

    /**
     * Reservation backed by the shared counter store.
     *
     * <p>There is no pending-units bookkeeping here and nothing to do on {@link #commit()}: the
     * store counted the units at admission, so a commit only has to drop the cached usage (the
     * provider-derived count now includes them). {@link #release()} is the only path that gives
     * units back, and it must reach the shared store — otherwise the leaked unit would deny a
     * later request on <em>every</em> instance, not just this one.
     */
    private final class StoreBackedQuotaReservation implements QuotaReservation {

        private final String tenantId;
        private final QuotaKey key;
        private final long units;
        private volatile boolean committed;
        private volatile boolean finalized;

        StoreBackedQuotaReservation(String tenantId, QuotaKey key, long units) {
            this.tenantId = tenantId;
            this.key = key;
            this.units = units;
        }

        @Override
        public QuotaKey key() {
            return key;
        }

        @Override
        public long units() {
            return units;
        }

        @Override
        public boolean isCommitted() {
            return committed;
        }

        @Override
        public void commit() {
            if (finalized) {
                return;
            }
            finalized = true;
            committed = true;
            // The store already holds the units; evict so the next check sees the new count.
            invalidateUsageCache(tenantId, key);
            log.trace("Committed {} unit(s) of '{}' for tenant '{}'", units, key.key(), tenantId);
        }

        @Override
        public void release() {
            if (finalized) {
                return;
            }
            finalized = true;
            try {
                counterStore.release(tenantId, key.key(), units);
            } catch (RuntimeException e) {
                // The store's release() already logs; a leaked unit is conservative and the
                // reconciliation job repairs it.
                log.debug("Could not release {} unit(s) of '{}' for tenant '{}': {}",
                        units, key.key(), tenantId, e.getMessage());
            }
            invalidateUsageCache(tenantId, key);
            log.trace("Released {} unit(s) of '{}' for tenant '{}'", units, key.key(), tenantId);
        }
    }
}

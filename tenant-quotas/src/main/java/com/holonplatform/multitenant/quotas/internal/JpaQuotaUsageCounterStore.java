package com.holonplatform.multitenant.quotas.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.quotas.QuotaUsageCounterStore;
import com.holonplatform.multitenant.quotas.exception.QuotaStoreException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Instant;
import java.util.Objects;

/**
 * JPA-backed {@link QuotaUsageCounterStore} over the {@code tenant_quota_usage} table.
 *
 * <h2>Why this shape</h2>
 * <p>The whole point of this class is that the admission decision is <em>one statement</em>: a
 * conditional {@code UPDATE} that increments only when the limit allows it, declared on
 * {@link TenantQuotaUsageRepository} as a {@code @Modifying @Query}. It is the same SQL the
 * former JDBC implementation issued — still exactly the same statement on H2 and PostgreSQL —
 * but it now runs through the application's JPA persistence unit instead of raw JDBC.
 *
 * <h2>Seeding</h2>
 * <p>The first reservation for a (tenant, key) creates the row with the usage reported by the
 * providers. The insert is attempted and a primary-key violation is swallowed as "somebody else
 * seeded it". Each repository call owns its transaction ({@code REQUIRES_NEW}), so a rejected
 * seed rolls back only itself and leaves the guarded update that follows unaffected.
 *
 * <h2>Tenant routing</h2>
 * <p>The counters live in the tenant's schema. No platform scope is opened for the counter
 * operations, so the framework's tenant-aware DataSource routes the connection from the caller's
 * tenant context; callers are required to have the tenant bound, and the quota service enforces
 * that before it reaches here. {@link #isReachable()} is the one exception: it runs in platform
 * scope because a health probe runs on an actuator thread where no tenant is bound, and probing
 * without a tenant would fail the tenant-aware DataSource's fail-closed check rather than test
 * the database.
 *
 * @since 1.1.0
 */
public class JpaQuotaUsageCounterStore implements QuotaUsageCounterStore {

    private static final Logger log = LoggerFactory.getLogger(JpaQuotaUsageCounterStore.class);

    /** Table created by {@code V1.6__operations.sql}. */
    public static final String TABLE_NAME = TenantQuotaUsageEntity.TABLE_NAME;

    private final TenantQuotaUsageRepository repository;

    /**
     * @param repository repository over {@code tenant_quota_usage}; must not be null
     */
    public JpaQuotaUsageCounterStore(TenantQuotaUsageRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
    }

    @Override
    public long currentUsage(String tenantId, String quotaKey) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(quotaKey, "quotaKey must not be null");
        try {
            return repository.findUsedUnits(tenantId, quotaKey)
                    .map(used -> Math.max(0L, used))
                    .orElse(0L);
        } catch (RuntimeException e) {
            throw new QuotaStoreException(tenantId, quotaKey,
                    "Could not read the quota usage counter for key '" + quotaKey + "'", e);
        }
    }

    @Override
    public boolean tryReserve(String tenantId, String quotaKey, long units, long limit, long seedUsage) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(quotaKey, "quotaKey must not be null");
        if (units <= 0) {
            throw new IllegalArgumentException("units must be positive");
        }
        try {
            seedIfAbsent(tenantId, quotaKey, seedUsage);
            Instant now = Instant.now();
            // The guard is the arbiter: the row is updated only when it still fits the limit, so
            // two instances racing for the last unit produce one update of 1 and one update of 0 —
            // never two admissions.
            int updated = limit < 0
                    ? repository.incrementUnlimited(tenantId, quotaKey, units, now)
                    : repository.incrementGuarded(tenantId, quotaKey, units, limit, now);
            return updated == 1;
        } catch (RuntimeException e) {
            throw new QuotaStoreException(tenantId, quotaKey,
                    "Could not reserve " + units + " unit(s) of quota '" + quotaKey + "'", e);
        }
    }

    @Override
    public void release(String tenantId, String quotaKey, long units) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(quotaKey, "quotaKey must not be null");
        if (units <= 0) {
            return;
        }
        try {
            repository.releaseUnits(tenantId, quotaKey, units, Instant.now());
        } catch (RuntimeException e) {
            // Nothing was charged: the reservation stays counted, which is conservative (a
            // leaked unit denies a later request rather than admitting one too many) and the
            // reconciliation job resets it on its next pass.
            log.error("Could not release {} unit(s) of quota '{}' for tenant '{}' — the counter "
                    + "stays high until reconciliation repairs it", units, quotaKey, tenantId, e);
        }
    }

    @Override
    public void resetUsage(String tenantId, String quotaKey, long actualUsage) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(quotaKey, "quotaKey must not be null");
        long safeUsage = Math.max(0L, actualUsage);
        try {
            if (repository.resetUsedUnits(tenantId, quotaKey, safeUsage, Instant.now()) == 1) {
                return;
            }
            // No row yet: insert, and if another instance inserted concurrently, retry the update.
            boolean inserted;
            try {
                repository.insertIfAbsent(tenantId, quotaKey, safeUsage, Instant.now());
                inserted = true;
            } catch (DataIntegrityViolationException concurrentInsert) {
                inserted = false;
            }
            if (!inserted) {
                repository.resetUsedUnits(tenantId, quotaKey, safeUsage, Instant.now());
            }
        } catch (RuntimeException e) {
            throw new QuotaStoreException(tenantId, quotaKey,
                    "Could not reset the quota usage counter for key '" + quotaKey + "'", e);
        }
    }

    @Override
    public boolean isReachable() {
        try {
            Boolean reachable = TenantContext.callInPlatformScope(() -> {
                try {
                    return repository.probe() != null;
                } catch (RuntimeException e) {
                    log.debug("Quota counter store is not reachable: {}", e.getMessage());
                    return Boolean.FALSE;
                }
            });
            return Boolean.TRUE.equals(reachable);
        } catch (RuntimeException e) {
            log.debug("Quota counter store probe failed: {}", e.getMessage());
            return false;
        }
    }

    /**
     * Seeds a counter row for a pair that does not have one yet. A duplicate-key rejection means
     * another instance (or an earlier call) seeded it first, which is not an error.
     */
    private void seedIfAbsent(String tenantId, String quotaKey, long seedUsage) {
        try {
            repository.insertIfAbsent(tenantId, quotaKey, Math.max(0L, seedUsage), Instant.now());
        } catch (DataIntegrityViolationException rowAlreadyExists) {
            // The row is there, which is all the caller needs.
            log.debug("Quota counter for tenant '{}' key '{}' already seeded", tenantId, quotaKey);
        }
    }
}

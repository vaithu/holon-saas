package com.holonplatform.multitenant.quotas;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.quotas.exception.QuotaExceededException;
import com.holonplatform.multitenant.quotas.exception.QuotaStoreException;
import com.holonplatform.multitenant.quotas.internal.DefaultTenantQuotaService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests for the shared-ledger reservation path of {@link DefaultTenantQuotaService}: the
 * admission decision moves to the counter store, release reaches the store, and an unreachable
 * store fails closed.
 */
class DefaultTenantQuotaServiceSharedStoreTest {

    private static final String TENANT = "acme";
    private static final QuotaKey KEY = QuotaKeys.MAX_CONTACTS;

    private final AtomicLong providerUsage = new AtomicLong(0L);
    private final FakeCounterStore store = new FakeCounterStore();

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private void bindTenant() {
        TenantContext.set(TenantDetails.builder(TENANT)
                .plan(TenantPlan.FREE).status(TenantStatus.ACTIVE).build());
    }

    private DefaultTenantQuotaService service() {
        QuotaUsageProvider provider = new QuotaUsageProvider() {
            @Override public boolean supports(QuotaKey key) {
                return KEY.key().equals(key.key());
            }
            @Override public long getCurrentUsage(String tenantId, QuotaKey key) {
                return providerUsage.get();
            }
        };
        DefaultTenantQuotaService service = new DefaultTenantQuotaService(List.of(provider),
                false, 0L, QuotaEnforcementPolicy.strict(), store, QuotaMetricsRecorder.noop());
        service.registerQuota(QuotaDefinition.builder(KEY)
                .limit(TenantPlan.FREE, 3)
                .build());
        return service;
    }

    /** In-memory ledger with the same conditional-increment semantics as the JDBC store. */
    static final class FakeCounterStore implements QuotaUsageCounterStore {
        final Map<String, Long> counters = new ConcurrentHashMap<>();
        final AtomicBoolean fail = new AtomicBoolean(false);

        private String key(String tenantId, String quotaKey) {
            return tenantId + ':' + quotaKey;
        }

        @Override public long currentUsage(String tenantId, String quotaKey) {
            if (fail.get()) {
                throw new QuotaStoreException(tenantId, quotaKey, "store down", null);
            }
            return counters.getOrDefault(key(tenantId, quotaKey), 0L);
        }

        @Override public synchronized boolean tryReserve(String tenantId, String quotaKey,
                long units, long limit, long seedUsage) {
            if (fail.get()) {
                throw new QuotaStoreException(tenantId, quotaKey, "store down", null);
            }
            String k = key(tenantId, quotaKey);
            long used = counters.computeIfAbsent(k, ignored -> seedUsage);
            if (limit >= 0 && used + units > limit) {
                return false;
            }
            counters.put(k, used + units);
            return true;
        }

        @Override public synchronized void release(String tenantId, String quotaKey, long units) {
            if (fail.get()) {
                throw new QuotaStoreException(tenantId, quotaKey, "store down", null);
            }
            String k = key(tenantId, quotaKey);
            long used = counters.getOrDefault(k, 0L);
            counters.put(k, Math.max(0L, used - units));
        }

        @Override public void resetUsage(String tenantId, String quotaKey, long actualUsage) {
            counters.put(key(tenantId, quotaKey), actualUsage);
        }

        @Override public boolean isReachable() {
            return !fail.get();
        }
    }

    @Test
    @DisplayName("admission is decided by the store, seeded from the providers on first use")
    void reserve_usesSharedCounterSeededFromProvider() {
        bindTenant();
        providerUsage.set(2L);
        DefaultTenantQuotaService service = service();

        QuotaReservation reservation = service.reserve(TENANT, KEY, 1L);

        assertThat(reservation.units()).isEqualTo(1L);
        assertThat(store.currentUsage(TENANT, KEY.key())).isEqualTo(3L); // seed 2 + 1 reserved
    }

    @Test
    @DisplayName("the reservation is refused when the shared counter is at the limit")
    void reserve_refusedWhenCounterAtLimit() {
        bindTenant();
        providerUsage.set(3L);
        DefaultTenantQuotaService service = service();

        assertThatThrownBy(() -> service.reserve(TENANT, KEY, 1L))
                .isInstanceOf(QuotaExceededException.class);
        assertThat(store.currentUsage(TENANT, KEY.key())).isEqualTo(3L);
    }

    @Test
    @DisplayName("release gives the units back to the shared counter; commit keeps them")
    void release_returnsUnitsToTheStore() {
        bindTenant();
        DefaultTenantQuotaService service = service();

        QuotaReservation released = service.reserve(TENANT, KEY, 2L);
        released.release();
        assertThat(store.currentUsage(TENANT, KEY.key())).isZero();

        QuotaReservation committed = service.reserve(TENANT, KEY, 1L);
        committed.commit();
        assertThat(committed.isCommitted()).isTrue();
        assertThat(store.currentUsage(TENANT, KEY.key())).isEqualTo(1L);

        // Both operations are idempotent.
        committed.commit();
        released.release();
        assertThat(store.currentUsage(TENANT, KEY.key())).isEqualTo(1L);
    }

    @Test
    @DisplayName("an unreachable ledger fails closed instead of granting an unlimited quota")
    void reserve_failsClosedWhenStoreUnavailable() {
        bindTenant();
        store.fail.set(true);
        DefaultTenantQuotaService service = service();

        assertThatThrownBy(() -> service.reserve(TENANT, KEY, 1L))
                .isInstanceOf(QuotaStoreException.class);
    }
}

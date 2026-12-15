package com.holonplatform.multitenant.quotas;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.job.JobLock;
import com.holonplatform.multitenant.job.JobLock.JobLockHandle;
import com.holonplatform.multitenant.quotas.internal.QuotaReconciliationJob;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests for {@link QuotaReconciliationJob}: it repairs drift, leaves matching counters alone and
 * is gated by the distributed lock.
 */
class QuotaReconciliationJobTest {

    // Derived from the enum rather than hard-coded: the job looks counters up by
    // definition.key().key(), so a literal that drifts from QuotaKeys silently stops matching.
    private static final String KEY = QuotaKeys.MAX_CONTACTS.key();

    private final TenantQuotaService quotaService = mock(TenantQuotaService.class);
    private final FakeJobLock lock = new FakeJobLock();

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    /** Minimal JobLock fake. */
    static final class FakeJobLock implements JobLock {
        boolean granted = true;
        boolean held = true;
        String lockName;
        boolean closed;

        @Override
        public Optional<JobLockHandle> tryAcquire(String lockName, Duration lease) {
            this.lockName = lockName;
            if (!granted) {
                return Optional.empty();
            }
            return Optional.of(new JobLockHandle() {
                @Override public boolean isHeld() { return held; }
                @Override public void close() { closed = true; }
            });
        }
    }

    /** In-memory store: enough to observe what the job writes, with no database. */
    static final class InMemoryStore implements QuotaUsageCounterStore {
        final Map<String, Long> counters = new ConcurrentHashMap<>();
        final List<String> resets = new ArrayList<>();

        @Override public long currentUsage(String tenantId, String quotaKey) {
            return counters.getOrDefault(tenantId + ':' + quotaKey, 0L);
        }
        @Override public boolean tryReserve(String tenantId, String quotaKey, long units, long limit, long seed) {
            throw new UnsupportedOperationException("not used by the reconciliation job");
        }
        @Override public void release(String tenantId, String quotaKey, long units) {
            throw new UnsupportedOperationException("not used by the reconciliation job");
        }
        @Override public void resetUsage(String tenantId, String quotaKey, long actualUsage) {
            counters.put(tenantId + ':' + quotaKey, actualUsage);
            resets.add(tenantId + ':' + quotaKey + '=' + actualUsage);
        }
        @Override public boolean isReachable() {
            return true;
        }
    }

    private final InMemoryStore store = new InMemoryStore();

    private static TenantDetails tenant(String id) {
        return TenantDetails.builder(id).plan(TenantPlan.FREE).status(TenantStatus.ACTIVE).build();
    }

    private QuotaDefinition definition() {
        return QuotaDefinition.builder(QuotaKeys.MAX_CONTACTS)
                .limit(TenantPlan.FREE, 10)
                .build();
    }

    private QuotaUsageProvider providerReturning(long usage) {
        return new QuotaUsageProvider() {
            @Override public boolean supports(QuotaKey key) {
                return KEY.equals(key.key());
            }
            @Override public long getCurrentUsage(String tenantId, QuotaKey key) {
                return usage;
            }
        };
    }

    private QuotaReconciliationJob job(QuotaUsageProvider provider, List<TenantDetails> tenants) {
        return new QuotaReconciliationJob(lock, quotaService, List.of(provider), store, () -> tenants);
    }

    @Test
    @DisplayName("a drifted counter is reset to the provider count")
    void run_repairsDrift() {
        when(quotaService.listDefinitions()).thenReturn(List.of(definition()));
        store.counters.put("acme:" + KEY, 9L);

        long repaired = job(providerReturning(4L), List.of(tenant("acme"))).run();

        assertThat(repaired).isEqualTo(1L);
        assertThat(store.currentUsage("acme", KEY)).isEqualTo(4L);
        verify(quotaService).invalidateUsageCache("acme", QuotaKeys.MAX_CONTACTS);
        assertThat(lock.lockName).isEqualTo(QuotaReconciliationJob.LOCK_NAME);
        assertThat(lock.closed).isTrue();
        assertThat(TenantContext.peekTenantId()).isNull();
    }

    @Test
    @DisplayName("a counter that already matches is not rewritten")
    void run_leavesMatchingCountersAlone() {
        when(quotaService.listDefinitions()).thenReturn(List.of(definition()));
        store.counters.put("acme:" + KEY, 4L);

        long repaired = job(providerReturning(4L), List.of(tenant("acme"))).run();

        assertThat(repaired).isZero();
        assertThat(store.resets).isEmpty();
    }

    @Test
    @DisplayName("keys without an authoritative provider are left alone: zero would wipe real reservations")
    void run_skipsKeysWithoutProvider() {
        when(quotaService.listDefinitions()).thenReturn(List.of(definition()));
        store.counters.put("acme:" + KEY, 4L);
        QuotaUsageProvider unrelated = new QuotaUsageProvider() {
            @Override public boolean supports(QuotaKey key) { return false; }
            @Override public long getCurrentUsage(String tenantId, QuotaKey key) { return 0L; }
        };

        long repaired = job(unrelated, List.of(tenant("acme"))).run();

        assertThat(repaired).isZero();
        assertThat(store.currentUsage("acme", KEY)).isEqualTo(4L);
    }

    @Test
    @DisplayName("when another instance holds the lock the sweep does nothing")
    void run_doesNothingWithoutLock() {
        when(quotaService.listDefinitions()).thenReturn(List.of(definition()));
        store.counters.put("acme:" + KEY, 9L);
        lock.granted = false;

        assertThat(job(providerReturning(4L), List.of(tenant("acme"))).run()).isZero();
        assertThat(store.currentUsage("acme", KEY)).isEqualTo(9L);
    }

    @Test
    @DisplayName("a sweep that loses its lease stops instead of racing the new owner")
    void run_stopsWhenLeaseLost() {
        when(quotaService.listDefinitions()).thenReturn(List.of(definition()));
        store.counters.put("acme:" + KEY, 9L);
        store.counters.put("globex:" + KEY, 9L);
        lock.held = false;

        long repaired = job(providerReturning(4L), List.of(tenant("acme"), tenant("globex"))).run();

        // The first tenant is reconciled, then the lost lease stops the pass.
        assertThat(repaired).isEqualTo(1L);
        assertThat(store.currentUsage("globex", KEY)).isEqualTo(9L);
    }
}

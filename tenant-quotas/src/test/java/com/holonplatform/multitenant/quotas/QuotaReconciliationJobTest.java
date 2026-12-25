package com.holonplatform.multitenant.quotas;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.job.JobLock;
import com.holonplatform.multitenant.job.JobLock.JobLockHandle;
import com.holonplatform.multitenant.job.JobRun;
import com.holonplatform.multitenant.job.JobRunOutcome;
import com.holonplatform.multitenant.job.JobRunRecorder;
import com.holonplatform.multitenant.job.JobRunState;
import com.holonplatform.multitenant.quotas.internal.QuotaReconciliationJob;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
        boolean fail;
        String lockName;
        boolean closed;

        @Override
        public Optional<JobLockHandle> tryAcquire(String lockName, Duration lease) {
            this.lockName = lockName;
            if (fail) {
                throw new IllegalStateException("lock store down");
            }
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

    /** Captures what the job recorded; the read side is not exercised here. */
    static final class CapturingRecorder implements JobRunRecorder {
        final List<JobRun> runs = new ArrayList<>();
        final List<String> skips = new ArrayList<>();

        @Override public void record(JobRun run) { runs.add(run); }
        @Override public void recordSkipped(String jobName, Instant at, String reason) { skips.add(reason); }
        @Override public List<JobRunState> latestRuns() { return List.of(); }
    }

    private QuotaReconciliationJob job(QuotaUsageProvider provider, List<TenantDetails> tenants,
            JobRunRecorder recorder) {
        return new QuotaReconciliationJob(lock, quotaService, List.of(provider), store, () -> tenants,
                QuotaReconciliationJob.DEFAULT_LEASE, Clock.systemUTC(), recorder);
    }

    @Test
    @DisplayName("a clean sweep is recorded as a success with what it corrected")
    void run_recordsACleanSweep() {
        when(quotaService.listDefinitions()).thenReturn(List.of(definition()));
        store.counters.put("acme:" + KEY, 9L);
        CapturingRecorder recorder = new CapturingRecorder();

        job(providerReturning(4L), List.of(tenant("acme")), recorder).run();

        assertThat(recorder.runs).hasSize(1);
        assertThat(recorder.runs.get(0).jobName()).isEqualTo(QuotaReconciliationJob.LOCK_NAME);
        assertThat(recorder.runs.get(0).outcome()).isEqualTo(JobRunOutcome.SUCCESS);
        assertThat(recorder.runs.get(0).items()).isEqualTo(1L);
        assertThat(recorder.skips).isEmpty();
    }

    @Test
    @DisplayName("a key that cannot be reconciled makes the sweep partial, and the detail says how many")
    void run_recordsAPartialSweep() {
        when(quotaService.listDefinitions()).thenReturn(List.of(definition()));
        store.counters.put("acme:" + KEY, 9L);
        QuotaUsageProvider broken = new QuotaUsageProvider() {
            @Override public boolean supports(QuotaKey key) { return KEY.equals(key.key()); }
            @Override public long getCurrentUsage(String tenantId, QuotaKey key) {
                throw new IllegalStateException("provider down");
            }
        };
        CapturingRecorder recorder = new CapturingRecorder();

        job(broken, List.of(tenant("acme")), recorder).run();

        assertThat(recorder.runs).hasSize(1);
        assertThat(recorder.runs.get(0).outcome()).isEqualTo(JobRunOutcome.PARTIAL);
        assertThat(recorder.runs.get(0).detail()).contains("1 unit(s) failed");
    }

    @Test
    @DisplayName("a sweep that lost its lease is partial, and the detail says so")
    void run_recordsALostLeaseAsPartial() {
        when(quotaService.listDefinitions()).thenReturn(List.of(definition()));
        store.counters.put("acme:" + KEY, 9L);
        store.counters.put("globex:" + KEY, 9L);
        lock.held = false;
        CapturingRecorder recorder = new CapturingRecorder();

        job(providerReturning(4L), List.of(tenant("acme"), tenant("globex")), recorder).run();

        assertThat(recorder.runs).hasSize(1);
        assertThat(recorder.runs.get(0).outcome()).isEqualTo(JobRunOutcome.PARTIAL);
        assertThat(recorder.runs.get(0).detail()).contains("lease was lost");
    }

    @Test
    @DisplayName("a sweep that could not read the tenant list is partial, not a clean run of nothing")
    void run_recordsAnUnreadableTenantListAsPartial() {
        when(quotaService.listDefinitions()).thenReturn(List.of(definition()));
        CapturingRecorder recorder = new CapturingRecorder();
        QuotaReconciliationJob job = new QuotaReconciliationJob(lock, quotaService,
                List.of(providerReturning(4L)), store,
                () -> {
                    throw new IllegalStateException("platform db down");
                },
                QuotaReconciliationJob.DEFAULT_LEASE, Clock.systemUTC(), recorder);

        assertThat(job.run()).isZero();

        assertThat(recorder.runs).hasSize(1);
        assertThat(recorder.runs.get(0).outcome()).isEqualTo(JobRunOutcome.PARTIAL);
        assertThat(recorder.runs.get(0).detail()).contains("the tenant list could not be read");
    }

    @Test
    @DisplayName("a sweep that did not start records a skip and no run")
    void run_recordsASkipWithoutARun() {
        lock.granted = false;
        CapturingRecorder recorder = new CapturingRecorder();

        job(providerReturning(4L), List.of(tenant("acme")), recorder).run();

        assertThat(recorder.runs).isEmpty();
        assertThat(recorder.skips).hasSize(1);
    }

    @Test
    @DisplayName("a lock store that fails is recorded as a failed attempt, and the failure still reaches the scheduler")
    void run_recordsAFailedAttempt() {
        lock.fail = true;
        CapturingRecorder recorder = new CapturingRecorder();

        assertThatThrownBy(() -> job(providerReturning(4L), List.of(tenant("acme")), recorder).run())
                .isInstanceOf(IllegalStateException.class);

        assertThat(recorder.runs).hasSize(1);
        assertThat(recorder.runs.get(0).outcome()).isEqualTo(JobRunOutcome.FAILED);
        assertThat(recorder.runs.get(0).detail()).isEqualTo("lock store down");
    }

    @Test
    @DisplayName("a recorder that throws does not fail a sweep that already did its work")
    void run_survivesARecorderThatThrows() {
        when(quotaService.listDefinitions()).thenReturn(List.of(definition()));
        store.counters.put("acme:" + KEY, 9L);
        JobRunRecorder broken = new JobRunRecorder() {
            @Override public void record(JobRun run) {
                throw new IllegalStateException("recorder down");
            }
            @Override public void recordSkipped(String jobName, Instant at, String reason) {
                throw new IllegalStateException("recorder down");
            }
            @Override public List<JobRunState> latestRuns() {
                return List.of();
            }
        };

        assertThat(job(providerReturning(4L), List.of(tenant("acme")), broken).run()).isEqualTo(1L);
    }
}

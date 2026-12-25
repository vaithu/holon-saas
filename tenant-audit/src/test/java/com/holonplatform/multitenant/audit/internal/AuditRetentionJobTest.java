package com.holonplatform.multitenant.audit.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.audit.AuditRetentionService;
import com.holonplatform.multitenant.job.JobLock;
import com.holonplatform.multitenant.job.JobLock.JobLockHandle;
import com.holonplatform.multitenant.job.JobRun;
import com.holonplatform.multitenant.job.JobRunOutcome;
import com.holonplatform.multitenant.job.JobRunRecorder;
import com.holonplatform.multitenant.job.JobRunState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Unit tests for {@link AuditRetentionJob}: the lock gate, per-tenant binding and failure
 * isolation. Uses an in-memory fake {@link JobLock} — no database, no scheduler.
 */
class AuditRetentionJobTest {

    private static final Instant NOW = Instant.parse("2025-01-31T12:00:00Z");
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    private static TenantDetails tenant(String id) {
        return TenantDetails.builder(id).plan(TenantPlan.FREE).status(TenantStatus.ACTIVE).build();
    }

    /** Fake lock: grants when {@link #granted} is true and records the requested lease. */
    static final class FakeJobLock implements JobLock {
        boolean granted = true;
        boolean fail;
        String lockName;
        Duration lease;
        boolean closed;

        @Override
        public Optional<JobLockHandle> tryAcquire(String lockName, Duration lease) {
            this.lockName = lockName;
            this.lease = lease;
            if (fail) {
                throw new IllegalStateException("lock store down");
            }
            if (!granted) {
                return Optional.empty();
            }
            return Optional.of(new JobLockHandle() {
                @Override public boolean isHeld() { return true; }
                @Override public void close() { closed = true; }
            });
        }
    }

    @Test
    @DisplayName("a pass purges each tenant with its own context bound and the configured cutoff")
    void run_purgesEachTenantInItsOwnContext() {
        FakeJobLock lock = new FakeJobLock();
        List<String> tenantsBound = new ArrayList<>();
        List<Instant> cutoffs = new ArrayList<>();
        AuditRetentionService retention = (tenantId, cutoff) -> {
            // The job must have bound the tenant before calling the service, so the service's
            // transaction opens on the right schema.
            tenantsBound.add(TenantContext.peekTenantId());
            cutoffs.add(cutoff);
            return "acme".equals(tenantId) ? 2L : 1L;
        };
        AuditRetentionJob job = new AuditRetentionJob(lock, retention,
                () -> List.of(tenant("acme"), tenant("globex")), Duration.ofDays(90),
                Duration.ofMinutes(5), clock);

        long purged = job.run();

        assertThat(purged).isEqualTo(3L);
        assertThat(tenantsBound).containsExactly("acme", "globex");
        assertThat(cutoffs).containsOnly(NOW.minus(Duration.ofDays(90)));
        assertThat(lock.lockName).isEqualTo(AuditRetentionJob.LOCK_NAME);
        assertThat(lock.lease).isEqualTo(Duration.ofMinutes(5));
        assertThat(lock.closed).isTrue();
        // The binding must be cleaned up again.
        assertThat(TenantContext.peekTenantId()).isNull();
    }

    @Test
    @DisplayName("when another instance holds the lock the pass does nothing")
    void run_whenLockNotAcquired_doesNothing() {
        FakeJobLock lock = new FakeJobLock();
        lock.granted = false;
        List<String> calls = new ArrayList<>();
        AuditRetentionJob job = new AuditRetentionJob(lock,
                (tenantId, cutoff) -> {
                    calls.add(tenantId);
                    return 1L;
                },
                () -> List.of(tenant("acme")), Duration.ofDays(1));

        assertThat(job.run()).isZero();
        assertThat(calls).isEmpty();
    }

    @Test
    @DisplayName("a failure for one tenant does not abort the remaining tenants")
    void run_failureIsIsolatedPerTenant() {
        FakeJobLock lock = new FakeJobLock();
        AuditRetentionJob job = new AuditRetentionJob(lock,
                (tenantId, cutoff) -> {
                    if ("acme".equals(tenantId)) {
                        throw new IllegalStateException("schema missing");
                    }
                    return 4L;
                },
                () -> List.of(tenant("acme"), tenant("globex")), Duration.ofDays(1));

        assertThat(job.run()).isEqualTo(4L);
        assertThat(TenantContext.peekTenantId()).isNull();
    }

    @Test
    @DisplayName("a failing tenant supplier skips the pass instead of throwing")
    void run_tenantSupplierFailure_skipsPass() {
        FakeJobLock lock = new FakeJobLock();
        AuditRetentionJob job = new AuditRetentionJob(lock, (tenantId, cutoff) -> 1L,
                () -> {
                    throw new IllegalStateException("platform db down");
                }, Duration.ofDays(1));

        assertThat(job.run()).isZero();
        assertThat(lock.closed).isTrue();
    }

    /** Captures what the job recorded; the read side is not exercised here. */
    static final class CapturingRecorder implements JobRunRecorder {
        final List<JobRun> runs = new ArrayList<>();
        final List<String> skips = new ArrayList<>();

        @Override public void record(JobRun run) { runs.add(run); }
        @Override public void recordSkipped(String jobName, Instant at, String reason) { skips.add(reason); }
        @Override public List<JobRunState> latestRuns() { return List.of(); }
    }

    @Test
    @DisplayName("a clean pass is recorded as a success with what it purged")
    void run_recordsACleanPass() {
        FakeJobLock lock = new FakeJobLock();
        CapturingRecorder recorder = new CapturingRecorder();
        AuditRetentionJob job = new AuditRetentionJob(lock, (tenantId, cutoff) -> 2L,
                () -> List.of(tenant("acme"), tenant("globex")), Duration.ofDays(90),
                Duration.ofMinutes(5), clock, recorder);

        job.run();

        assertThat(recorder.runs).hasSize(1);
        JobRun run = recorder.runs.get(0);
        assertThat(run.jobName()).isEqualTo(AuditRetentionJob.LOCK_NAME);
        assertThat(run.outcome()).isEqualTo(JobRunOutcome.SUCCESS);
        assertThat(run.items()).isEqualTo(4L);
        assertThat(run.detail()).contains("purged 4 entries");
        assertThat(recorder.skips).isEmpty();
    }

    @Test
    @DisplayName("a tenant that fails makes the pass partial, and the detail says how many")
    void run_recordsAPartialPass() {
        FakeJobLock lock = new FakeJobLock();
        CapturingRecorder recorder = new CapturingRecorder();
        AuditRetentionJob job = new AuditRetentionJob(lock,
                (tenantId, cutoff) -> {
                    if ("acme".equals(tenantId)) {
                        throw new IllegalStateException("schema missing");
                    }
                    return 4L;
                },
                () -> List.of(tenant("acme"), tenant("globex")), Duration.ofDays(1),
                Duration.ofMinutes(5), clock, recorder);

        job.run();

        assertThat(recorder.runs).hasSize(1);
        assertThat(recorder.runs.get(0).outcome()).isEqualTo(JobRunOutcome.PARTIAL);
        assertThat(recorder.runs.get(0).items()).isEqualTo(4L);
        assertThat(recorder.runs.get(0).detail()).contains("1 tenant(s) failed");
    }

    @Test
    @DisplayName("a pass that could not read the tenant list is partial, not a clean run of nothing")
    void run_recordsAnUnreadableTenantListAsPartial() {
        FakeJobLock lock = new FakeJobLock();
        CapturingRecorder recorder = new CapturingRecorder();
        AuditRetentionJob job = new AuditRetentionJob(lock, (tenantId, cutoff) -> 1L,
                () -> {
                    throw new IllegalStateException("platform db down");
                }, Duration.ofDays(1), Duration.ofMinutes(5), clock, recorder);

        assertThat(job.run()).isZero();

        assertThat(recorder.runs).hasSize(1);
        assertThat(recorder.runs.get(0).outcome()).isEqualTo(JobRunOutcome.PARTIAL);
        assertThat(recorder.runs.get(0).detail()).contains("the tenant list could not be read");
    }

    @Test
    @DisplayName("a pass that did not start records a skip and no run")
    void run_recordsASkipWithoutARun() {
        FakeJobLock lock = new FakeJobLock();
        lock.granted = false;
        CapturingRecorder recorder = new CapturingRecorder();
        AuditRetentionJob job = new AuditRetentionJob(lock, (tenantId, cutoff) -> 1L,
                () -> List.of(tenant("acme")), Duration.ofDays(1), Duration.ofMinutes(5), clock, recorder);

        job.run();

        assertThat(recorder.runs).isEmpty();
        assertThat(recorder.skips).hasSize(1);
    }

    @Test
    @DisplayName("a lock store that fails is recorded as a failed attempt, and the failure still reaches the scheduler")
    void run_recordsAFailedAttempt() {
        FakeJobLock lock = new FakeJobLock();
        lock.fail = true;
        CapturingRecorder recorder = new CapturingRecorder();
        AuditRetentionJob job = new AuditRetentionJob(lock, (tenantId, cutoff) -> 1L,
                () -> List.of(tenant("acme")), Duration.ofDays(1), Duration.ofMinutes(5), clock, recorder);

        assertThatThrownBy(job::run).isInstanceOf(IllegalStateException.class);

        assertThat(recorder.runs).hasSize(1);
        assertThat(recorder.runs.get(0).outcome()).isEqualTo(JobRunOutcome.FAILED);
        assertThat(recorder.runs.get(0).detail()).isEqualTo("lock store down");
        assertThat(recorder.skips).isEmpty();
    }

    @Test
    @DisplayName("a recorder that throws does not fail a pass that already did its work")
    void run_survivesARecorderThatThrows() {
        FakeJobLock lock = new FakeJobLock();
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
        AuditRetentionJob job = new AuditRetentionJob(lock, (tenantId, cutoff) -> 2L,
                () -> List.of(tenant("acme")), Duration.ofDays(1), Duration.ofMinutes(5), clock, broken);

        assertThat(job.run()).isEqualTo(2L);
    }
}

package com.holonplatform.multitenant.audit.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.audit.AuditRetentionService;
import com.holonplatform.multitenant.job.JobLock;
import com.holonplatform.multitenant.job.JobLock.JobLockHandle;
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
        String lockName;
        Duration lease;
        boolean closed;

        @Override
        public Optional<JobLockHandle> tryAcquire(String lockName, Duration lease) {
            this.lockName = lockName;
            this.lease = lease;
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
}

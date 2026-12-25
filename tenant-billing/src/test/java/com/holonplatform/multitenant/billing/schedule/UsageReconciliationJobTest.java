package com.holonplatform.multitenant.billing.schedule;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.billing.TenantBillingService;
import com.holonplatform.multitenant.billing.internal.InvoiceDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.UsageRecordDatastoreHelper;
import com.holonplatform.multitenant.billing.metering.UsageInvoiceService;
import com.holonplatform.multitenant.job.JobLock;
import com.holonplatform.multitenant.job.JobLock.JobLockHandle;
import com.holonplatform.multitenant.job.JobRun;
import com.holonplatform.multitenant.job.JobRunOutcome;
import com.holonplatform.multitenant.job.JobRunRecorder;
import com.holonplatform.multitenant.job.JobRunState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * What {@link UsageReconciliationJob} records about a run: a clean run, a partial run when a tenant
 * failed or the tenant list could not be read, a skip when it never started, and a failed attempt
 * when the lock store is down. No database, no scheduler.
 */
class UsageReconciliationJobTest {

    private static final Duration LEASE = Duration.ofMinutes(10);
    private static final Instant NOW = Instant.parse("2025-01-31T12:00:00Z");

    private final BillingTenantDirectory tenantDirectory = mock(BillingTenantDirectory.class);
    private final TenantBillingService billingService = mock(TenantBillingService.class);
    private final UsageInvoiceService usageInvoiceService = mock(UsageInvoiceService.class);
    private final UsageRecordDatastoreHelper usageHelper = mock(UsageRecordDatastoreHelper.class);
    private final InvoiceDatastoreHelper invoiceHelper = mock(InvoiceDatastoreHelper.class);
    private final FakeJobLock lock = new FakeJobLock();
    private final CapturingRecorder recorder = new CapturingRecorder();

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    private static TenantDetails tenant(String id) {
        return TenantDetails.builder(id).plan(TenantPlan.FREE).status(TenantStatus.ACTIVE).build();
    }

    /** Fake lock: grants unless told otherwise, and can fail the way an unreachable store does. */
    static final class FakeJobLock implements JobLock {
        boolean granted = true;
        boolean fail;

        @Override
        public Optional<JobLockHandle> tryAcquire(String lockName, Duration lease) {
            if (fail) {
                throw new IllegalStateException("lock store down");
            }
            if (!granted) {
                return Optional.empty();
            }
            return Optional.of(new JobLockHandle() {
                @Override public boolean isHeld() { return true; }
                @Override public void close() { }
            });
        }
    }

    /** Captures what the job recorded; the read side is not exercised here. */
    static final class CapturingRecorder implements JobRunRecorder {
        final List<JobRun> runs = new ArrayList<>();
        final List<String> skips = new ArrayList<>();

        @Override public void record(JobRun run) { runs.add(run); }
        @Override public void recordSkipped(String jobName, Instant at, String reason) { skips.add(reason); }
        @Override public List<JobRunState> latestRuns() { return List.of(); }
    }

    private UsageReconciliationJob job() {
        return new UsageReconciliationJob(tenantDirectory, lock, billingService, usageInvoiceService,
                usageHelper, invoiceHelper, LEASE, null, recorder);
    }

    /** A tenant with no subscription and no invoiced usage: nothing to issue, nothing to repair. */
    private void tenantWithNothingToDo() {
        when(tenantDirectory.listTenants()).thenReturn(List.of(tenant("acme")));
        when(billingService.findByTenant("acme")).thenReturn(Optional.empty());
        when(usageInvoiceService.issueInvoice(eq("acme"), any(Instant.class), any(Instant.class)))
                .thenReturn(Optional.empty());
        when(usageHelper.findInvoiced(eq("acme"), anyInt(), anyInt())).thenReturn(List.of());
    }

    @Test
    @DisplayName("a clean run is recorded as a success")
    void run_recordsACleanRun() {
        tenantWithNothingToDo();

        job().run(NOW);

        assertThat(recorder.runs).hasSize(1);
        assertThat(recorder.runs.get(0).jobName()).isEqualTo(UsageReconciliationJob.LOCK_NAME);
        assertThat(recorder.runs.get(0).outcome()).isEqualTo(JobRunOutcome.SUCCESS);
        assertThat(recorder.skips).isEmpty();
    }

    @Test
    @DisplayName("a tenant that fails makes the run partial, and the detail says how many")
    void run_recordsAPartialRun() {
        when(tenantDirectory.listTenants()).thenReturn(List.of(tenant("acme")));
        when(billingService.findByTenant("acme")).thenThrow(new IllegalStateException("billing store down"));

        job().run(NOW);

        assertThat(recorder.runs).hasSize(1);
        assertThat(recorder.runs.get(0).outcome()).isEqualTo(JobRunOutcome.PARTIAL);
        assertThat(recorder.runs.get(0).detail()).contains("1 tenant(s) failed");
    }

    @Test
    @DisplayName("a run that could not read the tenant list is partial, not a clean run of nothing")
    void run_recordsAnUnreadableTenantListAsPartial() {
        when(tenantDirectory.listTenants()).thenThrow(new IllegalStateException("platform db down"));

        job().run(NOW);

        assertThat(recorder.runs).hasSize(1);
        assertThat(recorder.runs.get(0).outcome()).isEqualTo(JobRunOutcome.PARTIAL);
        assertThat(recorder.runs.get(0).detail()).contains("the tenant list could not be read");
    }

    @Test
    @DisplayName("a run that did not start records a skip and no run")
    void run_recordsASkipWithoutARun() {
        lock.granted = false;

        assertThat(job().run(NOW).skipped()).isTrue();

        assertThat(recorder.runs).isEmpty();
        assertThat(recorder.skips).hasSize(1);
    }

    @Test
    @DisplayName("a lock store that fails is recorded as a failed attempt, and the failure still reaches the scheduler")
    void run_recordsAFailedAttempt() {
        lock.fail = true;

        assertThatThrownBy(() -> job().run(NOW)).isInstanceOf(IllegalStateException.class);

        assertThat(recorder.runs).hasSize(1);
        assertThat(recorder.runs.get(0).outcome()).isEqualTo(JobRunOutcome.FAILED);
        assertThat(recorder.runs.get(0).detail()).isEqualTo("lock store down");
    }
}

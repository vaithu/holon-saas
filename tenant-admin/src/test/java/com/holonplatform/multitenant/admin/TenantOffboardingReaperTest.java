package com.holonplatform.multitenant.admin;

import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingReaper;
import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingReconciler;
import com.holonplatform.multitenant.job.JobLock;
import com.holonplatform.multitenant.job.JobRun;
import com.holonplatform.multitenant.job.JobRunOutcome;
import com.holonplatform.multitenant.job.JobRunRecorder;
import com.holonplatform.multitenant.job.JobRunState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class TenantOffboardingReaperTest {

	private static final Duration LEASE = Duration.ofMinutes(10);

	@Test
	@DisplayName("acquires the job lock, reconciles and releases the handle")
	void acquiresLockAndReconciles() {
		TenantOffboardingReconciler reconciler = mock(TenantOffboardingReconciler.class);
		JobLock jobLock = mock(JobLock.class);
		JobLock.JobLockHandle handle = mock(JobLock.JobLockHandle.class);
		when(jobLock.tryAcquire(anyString(), any(Duration.class))).thenReturn(Optional.of(handle));
		when(handle.isHeld()).thenReturn(true);
		when(reconciler.reconcile(any(BooleanSupplier.class))).thenReturn(3);

		new TenantOffboardingReaper(reconciler, jobLock, LEASE).reap();

		verify(jobLock).tryAcquire(TenantOffboardingReaper.LOCK_NAME, LEASE);
		verify(reconciler).reconcile(any(BooleanSupplier.class));
		verify(handle).close();
	}

	@Test
	@DisplayName("does nothing when another instance holds the lock")
	void skipsWhenLockUnavailable() {
		TenantOffboardingReconciler reconciler = mock(TenantOffboardingReconciler.class);
		JobLock jobLock = mock(JobLock.class);
		when(jobLock.tryAcquire(anyString(), any(Duration.class))).thenReturn(Optional.empty());

		new TenantOffboardingReaper(reconciler, jobLock, LEASE).reap();

		verifyNoInteractions(reconciler);
	}

	@Test
	@DisplayName("skips reconciliation when the acquired handle reports the lease is not held")
	void skipsWhenLeaseNotHeld() {
		TenantOffboardingReconciler reconciler = mock(TenantOffboardingReconciler.class);
		JobLock jobLock = mock(JobLock.class);
		JobLock.JobLockHandle handle = mock(JobLock.JobLockHandle.class);
		when(jobLock.tryAcquire(anyString(), any(Duration.class))).thenReturn(Optional.of(handle));
		when(handle.isHeld()).thenReturn(false);

		new TenantOffboardingReaper(reconciler, jobLock, LEASE).reap();

		verifyNoInteractions(reconciler);
		verify(handle).close();
	}

	@Test
	@DisplayName("a failing lock store fails closed without throwing")
	void lockFailureIsSwallowed() {
		TenantOffboardingReconciler reconciler = mock(TenantOffboardingReconciler.class);
		JobLock jobLock = mock(JobLock.class);
		when(jobLock.tryAcquire(anyString(), any(Duration.class)))
				.thenThrow(new RuntimeException("lock store down"));

		assertThatCode(() -> new TenantOffboardingReaper(reconciler, jobLock, LEASE).reap())
				.doesNotThrowAnyException();
		verifyNoInteractions(reconciler);
	}

	@Test
	@DisplayName("rejects a non-positive lease")
	void rejectsNonPositiveLease() {
		TenantOffboardingReconciler reconciler = mock(TenantOffboardingReconciler.class);
		JobLock jobLock = mock(JobLock.class);

		assertThatIllegalArgumentException()
				.isThrownBy(() -> new TenantOffboardingReaper(reconciler, jobLock, Duration.ZERO));
	}

	/** Captures what the reaper recorded; the read side is not exercised here. */
	static final class CapturingRecorder implements JobRunRecorder {
		final List<JobRun> runs = new ArrayList<>();
		final List<String> skips = new ArrayList<>();

		@Override public void record(JobRun run) { runs.add(run); }
		@Override public void recordSkipped(String jobName, Instant at, String reason) { skips.add(reason); }
		@Override public List<JobRunState> latestRuns() { return List.of(); }
	}

	@Test
	@DisplayName("records a clean reconciliation with what it advanced")
	void recordsACleanRun() {
		TenantOffboardingReconciler reconciler = mock(TenantOffboardingReconciler.class);
		JobLock jobLock = mock(JobLock.class);
		JobLock.JobLockHandle handle = mock(JobLock.JobLockHandle.class);
		when(jobLock.tryAcquire(anyString(), any(Duration.class))).thenReturn(Optional.of(handle));
		when(handle.isHeld()).thenReturn(true);
		when(reconciler.reconcile(any(BooleanSupplier.class))).thenReturn(3);
		CapturingRecorder recorder = new CapturingRecorder();

		new TenantOffboardingReaper(reconciler, jobLock, LEASE, recorder).reap();

		assertThat(recorder.runs).hasSize(1);
		assertThat(recorder.runs.get(0).jobName()).isEqualTo(TenantOffboardingReaper.LOCK_NAME);
		assertThat(recorder.runs.get(0).outcome()).isEqualTo(JobRunOutcome.SUCCESS);
		assertThat(recorder.runs.get(0).items()).isEqualTo(3L);
		assertThat(recorder.skips).isEmpty();
	}

	@Test
	@DisplayName("records a skip, not a run, when another instance holds the lock")
	void recordsASkip() {
		TenantOffboardingReconciler reconciler = mock(TenantOffboardingReconciler.class);
		JobLock jobLock = mock(JobLock.class);
		when(jobLock.tryAcquire(anyString(), any(Duration.class))).thenReturn(Optional.empty());
		CapturingRecorder recorder = new CapturingRecorder();

		new TenantOffboardingReaper(reconciler, jobLock, LEASE, recorder).reap();

		assertThat(recorder.runs).isEmpty();
		assertThat(recorder.skips).hasSize(1);
	}

	@Test
	@DisplayName("records a failed attempt when the lock store is down")
	void recordsAFailedLockStore() {
		TenantOffboardingReconciler reconciler = mock(TenantOffboardingReconciler.class);
		JobLock jobLock = mock(JobLock.class);
		when(jobLock.tryAcquire(anyString(), any(Duration.class)))
				.thenThrow(new RuntimeException("lock store down"));
		CapturingRecorder recorder = new CapturingRecorder();

		new TenantOffboardingReaper(reconciler, jobLock, LEASE, recorder).reap();

		assertThat(recorder.runs).hasSize(1);
		assertThat(recorder.runs.get(0).outcome()).isEqualTo(JobRunOutcome.FAILED);
		assertThat(recorder.runs.get(0).detail()).isEqualTo("lock store down");
	}

	@Test
	@DisplayName("records a failed run when reconciliation throws")
	void recordsAFailedReconciliation() {
		TenantOffboardingReconciler reconciler = mock(TenantOffboardingReconciler.class);
		JobLock jobLock = mock(JobLock.class);
		JobLock.JobLockHandle handle = mock(JobLock.JobLockHandle.class);
		when(jobLock.tryAcquire(anyString(), any(Duration.class))).thenReturn(Optional.of(handle));
		when(handle.isHeld()).thenReturn(true);
		when(reconciler.reconcile(any(BooleanSupplier.class)))
				.thenThrow(new RuntimeException("purge failed"));
		CapturingRecorder recorder = new CapturingRecorder();

		new TenantOffboardingReaper(reconciler, jobLock, LEASE, recorder).reap();

		assertThat(recorder.runs).hasSize(1);
		assertThat(recorder.runs.get(0).outcome()).isEqualTo(JobRunOutcome.FAILED);
		assertThat(recorder.runs.get(0).detail()).isEqualTo("purge failed");
		verify(handle).close();
	}

	@Test
	@DisplayName("records a partial run when the lease was lost during reconciliation")
	void recordsAPartialRunWhenTheLeaseIsLost() {
		TenantOffboardingReconciler reconciler = mock(TenantOffboardingReconciler.class);
		JobLock jobLock = mock(JobLock.class);
		JobLock.JobLockHandle handle = mock(JobLock.JobLockHandle.class);
		when(jobLock.tryAcquire(anyString(), any(Duration.class))).thenReturn(Optional.of(handle));
		// Held on acquisition, lost by the time the reconciler has stopped.
		when(handle.isHeld()).thenReturn(true, false);
		when(reconciler.reconcile(any(BooleanSupplier.class))).thenReturn(1);
		CapturingRecorder recorder = new CapturingRecorder();

		new TenantOffboardingReaper(reconciler, jobLock, LEASE, recorder).reap();

		assertThat(recorder.runs).hasSize(1);
		assertThat(recorder.runs.get(0).outcome()).isEqualTo(JobRunOutcome.PARTIAL);
		assertThat(recorder.runs.get(0).detail()).contains("lease was lost");
	}
}

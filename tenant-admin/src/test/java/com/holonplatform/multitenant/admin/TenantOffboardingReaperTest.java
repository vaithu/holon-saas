package com.holonplatform.multitenant.admin;

import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingReaper;
import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingReconciler;
import com.holonplatform.multitenant.job.JobLock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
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
}

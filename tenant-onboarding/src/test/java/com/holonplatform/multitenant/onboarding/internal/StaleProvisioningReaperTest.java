package com.holonplatform.multitenant.onboarding.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.job.JobLock;
import com.holonplatform.multitenant.job.JobRun;
import com.holonplatform.multitenant.job.JobRunOutcome;
import com.holonplatform.multitenant.job.JobRunRecorder;
import com.holonplatform.multitenant.job.JobRunState;
import com.holonplatform.multitenant.onboarding.TenantOnboardingResult;
import com.holonplatform.multitenant.onboarding.TenantOnboardingService;
import com.holonplatform.multitenant.onboarding.TenantRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link StaleProvisioningReaper}.
 */
@ExtendWith(MockitoExtension.class)
class StaleProvisioningReaperTest {

	private static final Duration STALE_AFTER = Duration.ofMinutes(30);
	private static final Duration ABANDON_AFTER = Duration.ofHours(24);
	private static final Duration LEASE = Duration.ofMinutes(5);

	@Mock TenantOnboardingService onboardingService;
	@Mock TenantRepository tenantRepository;
	@Mock JobLock jobLock;
	@Mock JobLock.JobLockHandle handle;

	private StaleProvisioningReaper reaper() {
		return new StaleProvisioningReaper(onboardingService, tenantRepository, jobLock,
				STALE_AFTER, ABANDON_AFTER, LEASE);
	}

	@Test
	void reap_resumesStaleTenants_andAbandonsOnlyAfterAbandonAge() {
		when(jobLock.tryAcquire(anyString(), any(Duration.class))).thenReturn(Optional.of(handle));
		when(handle.isHeld()).thenReturn(true);

		TenantDetails stale = provisioningTenant("stale",
				System.currentTimeMillis() - Duration.ofHours(2).toMillis());
		// No provisioning timestamp at all: a legacy/manual row must not strand forever either.
		TenantDetails legacy = TenantDetails.builder("legacy").plan(TenantPlan.FREE)
				.status(TenantStatus.PROVISIONING).build();
		TenantDetails fresh = provisioningTenant("fresh", System.currentTimeMillis());
		TenantDetails active = TenantDetails.builder("active").plan(TenantPlan.FREE)
				.status(TenantStatus.ACTIVE).build();
		when(tenantRepository.findAll()).thenReturn(List.of(stale, legacy, fresh, active));
		when(onboardingService.resumeProvisioning("stale"))
				.thenReturn(TenantOnboardingResult.success(active));
		when(onboardingService.cleanupStaleProvisioning(any(Duration.class), any(BooleanSupplier.class)))
				.thenReturn(0);

		reaper().reap();

		verify(jobLock).tryAcquire(StaleProvisioningReaper.LOCK_NAME, LEASE);
		verify(onboardingService).resumeProvisioning("stale");
		verify(onboardingService).resumeProvisioning("legacy");
		verify(onboardingService, never()).resumeProvisioning("fresh");
		verify(onboardingService, never()).resumeProvisioning("active");
		// The abandon phase runs with the configured abandon age, not the stale-resume age.
		verify(onboardingService).cleanupStaleProvisioning(eq(ABANDON_AFTER), any(BooleanSupplier.class));
		verify(handle).close();
	}

	@Test
	void reap_skipsEverythingWhenLockHeldElsewhere() {
		when(jobLock.tryAcquire(anyString(), any(Duration.class))).thenReturn(Optional.empty());

		reaper().reap();

		verifyNoInteractions(onboardingService, tenantRepository);
	}

	@Test
	void reap_stopsBeforeAbandonWhenLeaseLost() {
		when(jobLock.tryAcquire(anyString(), any(Duration.class))).thenReturn(Optional.of(handle));
		// 1st call: acquisition check in reap(); 2nd: per-tenant lease check in the resume loop;
		// 3rd: the guard before the abandon phase — lost there.
		when(handle.isHeld()).thenReturn(true, true, false);
		when(tenantRepository.findAll()).thenReturn(List.of(
				provisioningTenant("stale", System.currentTimeMillis() - Duration.ofHours(2).toMillis())));

		reaper().reap();

		verify(onboardingService, never()).cleanupStaleProvisioning(any(Duration.class), any(BooleanSupplier.class));
		verify(handle).close();
	}

	@Test
	void reap_failedResume_doesNotStopTheOtherTenants() {
		when(jobLock.tryAcquire(anyString(), any(Duration.class))).thenReturn(Optional.of(handle));
		when(handle.isHeld()).thenReturn(true);
		when(tenantRepository.findAll()).thenReturn(List.of(
				provisioningTenant("first", System.currentTimeMillis() - Duration.ofHours(2).toMillis()),
				provisioningTenant("second", System.currentTimeMillis() - Duration.ofHours(2).toMillis())));
		when(onboardingService.resumeProvisioning("first"))
				.thenThrow(new RuntimeException("migration failed"));

		reaper().reap();

		verify(onboardingService).resumeProvisioning("first");
		verify(onboardingService).resumeProvisioning("second");
		verify(handle).close();
	}

	@Test
	void reap_lockStoreUnreachable_skipsRunInsteadOfForcingIt() {
		when(jobLock.tryAcquire(anyString(), any(Duration.class)))
				.thenThrow(new RuntimeException("lock store unreachable"));

		assertThatCode(() -> reaper().reap()).doesNotThrowAnyException();

		verifyNoInteractions(onboardingService, tenantRepository);
	}

	@Test
	void reap_readsTenantsInPlatformScope() {
		when(jobLock.tryAcquire(anyString(), any(Duration.class))).thenReturn(Optional.of(handle));
		when(handle.isHeld()).thenReturn(true);
		List<Boolean> platformScopeDuringRead = new java.util.ArrayList<>();
		when(tenantRepository.findAll()).thenAnswer(invocation -> {
			platformScopeDuringRead.add(TenantContext.isPlatformScope());
			return List.of();
		});
		when(onboardingService.cleanupStaleProvisioning(any(Duration.class), any(BooleanSupplier.class)))
				.thenReturn(0);

		reaper().reap();

		// The tenant registry lives in the platform schema: reading it outside platform scope is
		// what the fail-closed tenant DataSource refuses.
		assertThat(platformScopeDuringRead).containsExactly(true);
	}

	@Test
	void constructor_rejectsAbandonAgeShorterThanStaleAge() {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> new StaleProvisioningReaper(onboardingService, tenantRepository,
						jobLock, Duration.ofHours(2), Duration.ofMinutes(10), LEASE))
				.withMessageContaining("abandonAfter");
	}

	@Test
	void constructor_rejectsNonPositiveLease() {
		assertThatIllegalArgumentException()
				.isThrownBy(() -> new StaleProvisioningReaper(onboardingService, tenantRepository,
						jobLock, STALE_AFTER, ABANDON_AFTER, Duration.ZERO))
				.withMessageContaining("lease");
	}

	private static TenantDetails provisioningTenant(String tenantId, long startedAtMillis) {
		return TenantDetails.builder(tenantId).plan(TenantPlan.FREE)
				.status(TenantStatus.PROVISIONING)
				.attribute(TenantOnboardingService.PROVISIONING_STARTED_AT_ATTRIBUTE,
						Long.toString(startedAtMillis))
				.build();
	}

	/** Captures what the reaper recorded; the read side is not exercised here. */
	static final class CapturingRecorder implements JobRunRecorder {
		final List<JobRun> runs = new ArrayList<>();
		final List<String> skips = new ArrayList<>();

		@Override public void record(JobRun run) { runs.add(run); }
		@Override public void recordSkipped(String jobName, Instant at, String reason) { skips.add(reason); }
		@Override public List<JobRunState> latestRuns() { return List.of(); }
	}

	private StaleProvisioningReaper reaper(JobRunRecorder recorder) {
		return new StaleProvisioningReaper(onboardingService, tenantRepository, jobLock,
				STALE_AFTER, ABANDON_AFTER, LEASE, recorder);
	}

	@Test
	void reap_recordsACleanRunWithWhatItRecovered() {
		when(jobLock.tryAcquire(anyString(), any(Duration.class))).thenReturn(Optional.of(handle));
		when(handle.isHeld()).thenReturn(true);
		when(tenantRepository.findAll()).thenReturn(List.of(
				provisioningTenant("stale", System.currentTimeMillis() - Duration.ofHours(2).toMillis())));
		when(onboardingService.resumeProvisioning("stale")).thenReturn(TenantOnboardingResult.success(
				TenantDetails.builder("stale").plan(TenantPlan.FREE).status(TenantStatus.ACTIVE).build()));
		when(onboardingService.cleanupStaleProvisioning(any(Duration.class), any(BooleanSupplier.class)))
				.thenReturn(0);
		CapturingRecorder recorder = new CapturingRecorder();

		reaper(recorder).reap();

		assertThat(recorder.runs).hasSize(1);
		assertThat(recorder.runs.get(0).jobName()).isEqualTo(StaleProvisioningReaper.LOCK_NAME);
		assertThat(recorder.runs.get(0).outcome()).isEqualTo(JobRunOutcome.SUCCESS);
		assertThat(recorder.runs.get(0).items()).isEqualTo(1L);
		assertThat(recorder.skips).isEmpty();
	}

	@Test
	void reap_recordsASkipWhenTheLockIsHeldElsewhere() {
		when(jobLock.tryAcquire(anyString(), any(Duration.class))).thenReturn(Optional.empty());
		CapturingRecorder recorder = new CapturingRecorder();

		reaper(recorder).reap();

		assertThat(recorder.runs).isEmpty();
		assertThat(recorder.skips).hasSize(1);
	}

	@Test
	void reap_recordsAFailedAttemptWhenTheLockStoreIsUnreachable() {
		when(jobLock.tryAcquire(anyString(), any(Duration.class)))
				.thenThrow(new RuntimeException("lock store unreachable"));
		CapturingRecorder recorder = new CapturingRecorder();

		reaper(recorder).reap();

		assertThat(recorder.runs).hasSize(1);
		assertThat(recorder.runs.get(0).outcome()).isEqualTo(JobRunOutcome.FAILED);
		assertThat(recorder.runs.get(0).detail()).isEqualTo("lock store unreachable");
	}

	@Test
	void reap_recordsAPartialRunWhenAResumeFails() {
		when(jobLock.tryAcquire(anyString(), any(Duration.class))).thenReturn(Optional.of(handle));
		when(handle.isHeld()).thenReturn(true);
		when(tenantRepository.findAll()).thenReturn(List.of(
				provisioningTenant("first", System.currentTimeMillis() - Duration.ofHours(2).toMillis())));
		when(onboardingService.resumeProvisioning("first")).thenThrow(new RuntimeException("migration failed"));
		when(onboardingService.cleanupStaleProvisioning(any(Duration.class), any(BooleanSupplier.class)))
				.thenReturn(0);
		CapturingRecorder recorder = new CapturingRecorder();

		reaper(recorder).reap();

		assertThat(recorder.runs).hasSize(1);
		assertThat(recorder.runs.get(0).outcome()).isEqualTo(JobRunOutcome.PARTIAL);
		assertThat(recorder.runs.get(0).detail()).contains("1 resume(s) failed");
	}

	@Test
	void reap_recordsAPartialRunWhenTheTenantListCannotBeRead() {
		when(jobLock.tryAcquire(anyString(), any(Duration.class))).thenReturn(Optional.of(handle));
		when(handle.isHeld()).thenReturn(true);
		when(tenantRepository.findAll()).thenThrow(new RuntimeException("platform db down"));
		when(onboardingService.cleanupStaleProvisioning(any(Duration.class), any(BooleanSupplier.class)))
				.thenReturn(0);
		CapturingRecorder recorder = new CapturingRecorder();

		reaper(recorder).reap();

		assertThat(recorder.runs).hasSize(1);
		assertThat(recorder.runs.get(0).outcome()).isEqualTo(JobRunOutcome.PARTIAL);
		assertThat(recorder.runs.get(0).detail()).contains("the tenant list could not be read");
	}
}

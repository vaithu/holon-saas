package com.holonplatform.multitenant.onboarding.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.job.JobLock;
import com.holonplatform.multitenant.job.JobRun;
import com.holonplatform.multitenant.job.JobRunRecorder;
import com.holonplatform.multitenant.onboarding.TenantOnboardingResult;
import com.holonplatform.multitenant.onboarding.TenantOnboardingService;
import com.holonplatform.multitenant.onboarding.TenantRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;

/**
 * Scheduled recovery job for tenants stranded in {@link TenantStatus#PROVISIONING}.
 *
 * <h2>Two phases, in order</h2>
 * <ol>
 *   <li><strong>Resume</strong> every tenant whose provisioning started longer than
 *       {@code staleAfter} ago: re-run schema migration and activate it
 *       ({@link TenantOnboardingService#resumeProvisioning(String)}). This recovers a tenant
 *       whose onboarding process crashed or lost its database connection mid-flight.</li>
 *   <li><strong>Abandon</strong> tenants that have been PROVISIONING longer than
 *       {@code abandonAfter} (default 24h): drop their schema and free the identifier
 *       ({@link TenantOnboardingService#cleanupStaleProvisioning(Duration, BooleanSupplier)}).
 *       A resume that fails transiently is retried on later runs and only abandoned once it
 *       exceeds this age.</li>
 * </ol>
 *
 * <h2>Locking</h2>
 * <p>The whole run is guarded by a {@link JobLock}; without it every instance would attempt the
 * same resume and migration concurrently. If the lease is lost mid-run, the loop stops before
 * touching the next tenant. Every step is idempotent and the history entry is persisted on the
 * tenant record, so a crashed run is safe to retry.
 */
public class StaleProvisioningReaper {

	private static final Logger log = LoggerFactory.getLogger(StaleProvisioningReaper.class);

	/** Stable job-lock name for cross-instance mutual exclusion. */
	public static final String LOCK_NAME = "tenant.provisioning.reaper";

	private final TenantOnboardingService onboardingService;
	private final TenantRepository tenantRepository;
	private final JobLock jobLock;
	private final Duration staleAfter;
	private final Duration abandonAfter;
	private final Duration lease;
	private final JobRunRecorder recorder;

	public StaleProvisioningReaper(TenantOnboardingService onboardingService,
			TenantRepository tenantRepository,
			JobLock jobLock,
			Duration staleAfter,
			Duration abandonAfter,
			Duration lease) {
		this(onboardingService, tenantRepository, jobLock, staleAfter, abandonAfter, lease,
				JobRunRecorder.noop());
	}

	/**
	 * @param recorder where a run leaves word of what it recovered and abandoned; a reaper that
	 *                 records nothing runs exactly as it does without one
	 */
	public StaleProvisioningReaper(TenantOnboardingService onboardingService,
			TenantRepository tenantRepository,
			JobLock jobLock,
			Duration staleAfter,
			Duration abandonAfter,
			Duration lease,
			JobRunRecorder recorder) {
		this.recorder = Objects.requireNonNull(recorder, "recorder must not be null");
		this.onboardingService = Objects.requireNonNull(onboardingService, "onboardingService must not be null");
		this.tenantRepository = Objects.requireNonNull(tenantRepository, "tenantRepository must not be null");
		this.jobLock = Objects.requireNonNull(jobLock, "jobLock must not be null");
		this.staleAfter = Objects.requireNonNull(staleAfter, "staleAfter must not be null");
		this.abandonAfter = Objects.requireNonNull(abandonAfter, "abandonAfter must not be null");
		this.lease = Objects.requireNonNull(lease, "lease must not be null");
		if (staleAfter.isNegative() || abandonAfter.isNegative()) {
			throw new IllegalArgumentException("staleAfter and abandonAfter must not be negative");
		}
		if (abandonAfter.compareTo(staleAfter) < 0) {
			throw new IllegalArgumentException(
					"abandonAfter (" + abandonAfter + ") must not be shorter than staleAfter (" + staleAfter + ")");
		}
		if (lease.isNegative() || lease.isZero()) {
			throw new IllegalArgumentException("lease must be strictly positive");
		}
	}

	/**
	 * Scheduled entry point. Interval is configured by
	 * {@code holon.tenant.onboarding.reaper.fixed-delay-ms} (default 60 seconds).
	 */
	@Scheduled(fixedDelayString = "${holon.tenant.onboarding.reaper.fixed-delay-ms:60000}")
	public void reap() {
		Instant startedAt = Instant.now();
		Optional<JobLock.JobLockHandle> acquired;
		try {
			acquired = jobLock.tryAcquire(LOCK_NAME, lease);
		} catch (RuntimeException e) {
			log.error("Could not acquire job lock '{}' — skipping stale provisioning recovery", LOCK_NAME, e);
			// The run never started, and an operator still has to see that it was attempted.
			record(JobRun.failed(LOCK_NAME, startedAt, Instant.now(), e));
			return;
		}
		if (acquired.isEmpty()) {
			log.debug("Job lock '{}' is held by another instance — skipping stale provisioning recovery",
					LOCK_NAME);
			recordSkipped(startedAt, "the lock is held by another instance");
			return;
		}
		JobLock.JobLockHandle handle = acquired.get();
		try {
			if (!handle.isHeld()) {
				log.warn("Job lock '{}' was not held on acquisition — skipping stale provisioning recovery",
						LOCK_NAME);
				recordSkipped(startedAt, "the lock was not held on acquisition");
				return;
			}
			ResumeOutcome resume = attemptResumeStale(handle::isHeld);
			long abandoned = 0L;
			boolean stoppedEarly = resume.stoppedEarly();
			if (handle.isHeld()) {
				int cleaned = onboardingService.cleanupStaleProvisioning(abandonAfter, handle::isHeld);
				abandoned = cleaned;
				if (cleaned > 0) {
					log.warn("Stale provisioning reaper abandoned {} tenant(s) older than {}",
							cleaned, abandonAfter);
				}
			} else {
				stoppedEarly = true;
			}
			// A run that stopped early, or could not read the tenant list, did not do what it was
			// asked to do: that is a partial run, never a clean one.
			long items = resume.resumed() + abandoned;
			boolean clean = resume.failed() == 0 && resume.enumerated() && !stoppedEarly;
			String detail = "resumed " + resume.resumed() + " and abandoned " + abandoned + " tenant(s)"
					+ (resume.enumerated() ? "" : "; the tenant list could not be read")
					+ (stoppedEarly ? "; the lease was lost and the run stopped early" : "")
					+ (resume.failed() == 0 ? "" : "; " + resume.failed() + " resume(s) failed");
			record(clean
					? JobRun.success(LOCK_NAME, startedAt, Instant.now(), items, detail)
					: JobRun.partial(LOCK_NAME, startedAt, Instant.now(), items, detail));
		} catch (RuntimeException e) {
			log.error("Stale provisioning recovery failed", e);
			record(JobRun.failed(LOCK_NAME, startedAt, Instant.now(), e));
		} finally {
			try {
				handle.close();
			} catch (RuntimeException e) {
				log.warn("Failed to release job lock '{}'", LOCK_NAME, e);
			}
		}
	}

	private ResumeOutcome attemptResumeStale(BooleanSupplier lockHeld) {
		List<TenantDetails> tenants;
		try {
			tenants = TenantContext.callInPlatformScope(() -> tenantRepository.findAll());
		} catch (RuntimeException e) {
			log.error("Could not list tenants for stale provisioning recovery", e);
			return new ResumeOutcome(0L, 0L, false, false);
		}
		if (tenants == null || tenants.isEmpty()) {
			return new ResumeOutcome(0L, 0L, true, false);
		}
		long resumed = 0L;
		long failed = 0L;
		long cutoff = System.currentTimeMillis() - staleAfter.toMillis();
		for (TenantDetails tenant : tenants) {
			if (!lockHeld.getAsBoolean()) {
				log.warn("Job lock lease lost — stopping stale provisioning recovery before next tenant");
				return new ResumeOutcome(resumed, failed, true, true);
			}
			if (tenant.status() != TenantStatus.PROVISIONING) {
				continue;
			}
			Long startedAt = parseTimestamp(
					tenant.attributes().get(TenantOnboardingService.PROVISIONING_STARTED_AT_ATTRIBUTE));
			if (startedAt != null && startedAt > cutoff) {
				continue;
			}
			try {
				TenantOnboardingResult result = onboardingService.resumeProvisioning(tenant.tenantId());
				if (result != null && result.success()) {
					resumed++;
					log.info("Recovered tenant '{}' stranded in PROVISIONING", tenant.tenantId());
				} else {
					// Not recovered: the tenant is still stranded and is retried on the next run.
					failed++;
					log.warn("Resuming tenant '{}' stranded in PROVISIONING did not succeed — will retry "
							+ "next run (abandoned after {})", tenant.tenantId(), abandonAfter);
				}
			} catch (RuntimeException e) {
				failed++;
				log.warn("Could not resume tenant '{}' stranded in PROVISIONING — will retry next run "
						+ "(abandoned after {})", tenant.tenantId(), abandonAfter, e);
			}
		}
		return new ResumeOutcome(resumed, failed, true, false);
	}

	// Recording must never break a run: a run that cannot even be described (or a recorder that
	// misbehaves) is logged, never thrown at the reaper that has already finished its work.
	private void record(JobRun run) {
		try {
			recorder.record(run);
		} catch (RuntimeException e) {
			log.warn("Could not record the '{}' run", LOCK_NAME, e);
		}
	}

	private void recordSkipped(Instant at, String reason) {
		try {
			recorder.recordSkipped(LOCK_NAME, at, reason);
		} catch (RuntimeException e) {
			log.warn("Could not record that '{}' was skipped", LOCK_NAME, e);
		}
	}

	/**
	 * What the resume phase did, and what it could not do: whether the tenant list could be read
	 * at all, and whether the run stopped because the lease was lost.
	 */
	private record ResumeOutcome(long resumed, long failed, boolean enumerated, boolean stoppedEarly) {
	}

	private static Long parseTimestamp(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		try {
			return Long.parseLong(value.trim());
		} catch (NumberFormatException e) {
			return null;
		}
	}
}

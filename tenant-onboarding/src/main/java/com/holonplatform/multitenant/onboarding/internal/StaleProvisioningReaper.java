package com.holonplatform.multitenant.onboarding.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.job.JobLock;
import com.holonplatform.multitenant.onboarding.TenantOnboardingResult;
import com.holonplatform.multitenant.onboarding.TenantOnboardingService;
import com.holonplatform.multitenant.onboarding.TenantRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Duration;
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

	public StaleProvisioningReaper(TenantOnboardingService onboardingService,
			TenantRepository tenantRepository,
			JobLock jobLock,
			Duration staleAfter,
			Duration abandonAfter,
			Duration lease) {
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
		Optional<JobLock.JobLockHandle> acquired;
		try {
			acquired = jobLock.tryAcquire(LOCK_NAME, lease);
		} catch (RuntimeException e) {
			log.error("Could not acquire job lock '{}' — skipping stale provisioning recovery", LOCK_NAME, e);
			return;
		}
		if (acquired.isEmpty()) {
			log.debug("Job lock '{}' is held by another instance — skipping stale provisioning recovery",
					LOCK_NAME);
			return;
		}
		JobLock.JobLockHandle handle = acquired.get();
		try {
			if (!handle.isHeld()) {
				log.warn("Job lock '{}' was not held on acquisition — skipping stale provisioning recovery",
						LOCK_NAME);
				return;
			}
			attemptResumeStale(handle::isHeld);
			if (handle.isHeld()) {
				int cleaned = onboardingService.cleanupStaleProvisioning(abandonAfter, handle::isHeld);
				if (cleaned > 0) {
					log.warn("Stale provisioning reaper abandoned {} tenant(s) older than {}",
							cleaned, abandonAfter);
				}
			}
		} catch (RuntimeException e) {
			log.error("Stale provisioning recovery failed", e);
		} finally {
			try {
				handle.close();
			} catch (RuntimeException e) {
				log.warn("Failed to release job lock '{}'", LOCK_NAME, e);
			}
		}
	}

	private void attemptResumeStale(BooleanSupplier lockHeld) {
		List<TenantDetails> tenants;
		try {
			tenants = TenantContext.callInPlatformScope(() -> tenantRepository.findAll());
		} catch (RuntimeException e) {
			log.error("Could not list tenants for stale provisioning recovery", e);
			return;
		}
		if (tenants == null || tenants.isEmpty()) {
			return;
		}
		long cutoff = System.currentTimeMillis() - staleAfter.toMillis();
		for (TenantDetails tenant : tenants) {
			if (!lockHeld.getAsBoolean()) {
				log.warn("Job lock lease lost — stopping stale provisioning recovery before next tenant");
				return;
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
					log.info("Recovered tenant '{}' stranded in PROVISIONING", tenant.tenantId());
				}
			} catch (RuntimeException e) {
				log.warn("Could not resume tenant '{}' stranded in PROVISIONING — will retry next run "
						+ "(abandoned after {})", tenant.tenantId(), abandonAfter, e);
			}
		}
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

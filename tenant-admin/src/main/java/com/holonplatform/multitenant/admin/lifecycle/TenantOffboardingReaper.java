package com.holonplatform.multitenant.admin.lifecycle;

import com.holonplatform.multitenant.job.JobLock;
import com.holonplatform.multitenant.job.JobRun;
import com.holonplatform.multitenant.job.JobRunRecorder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Scheduled driver for the tenant offboarding workflow.
 *
 * <p>Runs {@link TenantOffboardingReconciler#reconcile(java.util.function.BooleanSupplier)} while
 * holding a {@link JobLock}. The lock is mandatory: without it every instance in a multi-instance
 * deployment would resume and purge the same tenant concurrently — double export, double
 * purger invocation, a schema drop racing another instance's drop. When the lock cannot be
 * acquired (held elsewhere, or the lock store unreachable) the run is skipped, never forced.
 */
public class TenantOffboardingReaper {

	private static final Logger log = LoggerFactory.getLogger(TenantOffboardingReaper.class);

	/** Stable job-lock name for cross-instance mutual exclusion. */
	public static final String LOCK_NAME = "tenant.lifecycle.offboarding";

	private final TenantOffboardingReconciler reconciler;
	private final JobLock jobLock;
	private final Duration lease;
	private final JobRunRecorder recorder;

	public TenantOffboardingReaper(TenantOffboardingReconciler reconciler, JobLock jobLock, Duration lease) {
		this(reconciler, jobLock, lease, JobRunRecorder.noop());
	}

	/**
	 * @param recorder where a run leaves word of what it advanced; a reaper that records nothing
	 *                 runs exactly as it does without one
	 */
	public TenantOffboardingReaper(TenantOffboardingReconciler reconciler, JobLock jobLock, Duration lease,
			JobRunRecorder recorder) {
		this.recorder = Objects.requireNonNull(recorder, "recorder must not be null");
		this.reconciler = Objects.requireNonNull(reconciler, "reconciler must not be null");
		this.jobLock = Objects.requireNonNull(jobLock, "jobLock must not be null");
		this.lease = Objects.requireNonNull(lease, "lease must not be null");
		if (lease.isNegative() || lease.isZero()) {
			throw new IllegalArgumentException("lease must be strictly positive");
		}
	}

	/**
	 * Scheduled reconciliation entry point. The schedule interval is configured by
	 * {@code holon.tenant.lifecycle.reaper.fixed-delay-ms} (default 5 minutes).
	 */
	@Scheduled(fixedDelayString = "${holon.tenant.lifecycle.reaper.fixed-delay-ms:300000}")
	public void reap() {
		Instant startedAt = Instant.now();
		Optional<JobLock.JobLockHandle> acquired;
		try {
			acquired = jobLock.tryAcquire(LOCK_NAME, lease);
		} catch (RuntimeException e) {
			log.error("Could not acquire job lock '{}' — skipping offboarding reconciliation", LOCK_NAME, e);
			// The run never started, and an operator still has to see that it was attempted.
			record(JobRun.failed(LOCK_NAME, startedAt, Instant.now(), e));
			return;
		}
		if (acquired.isEmpty()) {
			log.debug("Job lock '{}' is held by another instance — skipping offboarding reconciliation", LOCK_NAME);
			recordSkipped(startedAt, "the lock is held by another instance");
			return;
		}
		JobLock.JobLockHandle handle = acquired.get();
		try {
			if (!handle.isHeld()) {
				log.warn("Job lock '{}' was not held on acquisition — skipping offboarding reconciliation", LOCK_NAME);
				recordSkipped(startedAt, "the lock was not held on acquisition");
				return;
			}
			int processed = reconciler.reconcile(handle::isHeld);
			if (processed > 0) {
				log.info("Offboarding reconciliation advanced {} tenant(s)", processed);
			}
			// The reconciler stops when the lease is lost; a run that stopped there did not finish
			// the work it was asked to do, so it is not recorded as a clean run.
			boolean held = handle.isHeld();
			String detail = "advanced " + processed + " tenant(s)"
					+ (held ? "" : "; the lease was lost and reconciliation stopped early");
			record(held
					? JobRun.success(LOCK_NAME, startedAt, Instant.now(), processed, detail)
					: JobRun.partial(LOCK_NAME, startedAt, Instant.now(), processed, detail));
		} catch (RuntimeException e) {
			log.error("Offboarding reconciliation failed", e);
			record(JobRun.failed(LOCK_NAME, startedAt, Instant.now(), e));
		} finally {
			try {
				handle.close();
			} catch (RuntimeException e) {
				log.warn("Failed to release job lock '{}'", LOCK_NAME, e);
			}
		}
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
}

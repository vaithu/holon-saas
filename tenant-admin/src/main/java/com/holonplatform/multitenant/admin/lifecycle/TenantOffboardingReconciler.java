package com.holonplatform.multitenant.admin.lifecycle;

import java.util.function.BooleanSupplier;

/**
 * System-side progression of the offboarding workflow.
 *
 * <p>Separate from {@link TenantOffboardingService} because it performs no authorization and
 * never <em>initiates</em> a termination: it only advances terminations that an authorized
 * operator already requested (resuming a crash-interrupted {@code TERMINATING} tenant) and
 * applies the disposition of {@code TERMINATED} tenants whose retention window has elapsed.
 * Intended to be driven by the scheduled reaper while holding a
 * {@link com.holonplatform.multitenant.job.JobLock}.
 */
public interface TenantOffboardingReconciler {

	/**
	 * Resumes interrupted terminations and purges/anonymises tenants whose retention has elapsed.
	 *
	 * <p>Failures for one tenant are logged and left for the next run; they do not prevent the
	 * remaining tenants from being processed.
	 *
	 * @return the number of tenants advanced by this call
	 */
	int reconcile();

	/**
	 * Reconciliation variant that checks the job-lock lease before each irreversible step.
	 *
	 * @param lockHeld returns {@code false} once the job lock lease is no longer believed held
	 * @return the number of tenants advanced
	 */
	default int reconcile(BooleanSupplier lockHeld) {
		return reconcile();
	}
}

package com.holonplatform.multitenant.job;

import java.time.Duration;
import java.util.Optional;

/**
 * Cluster-wide mutual exclusion for {@code @Scheduled} work.
 * <p>
 * Every scheduled job the framework ships (lifecycle reapers, billing renewal, audit retention,
 * quota reconciliation) must obtain its lock through this interface, never through a plain
 * {@code @Scheduled} method. A multi-instance deployment otherwise runs the job once per instance:
 * double invoicing, double erasure, double schema drops.
 * <p>
 * Implementations must be <em>fail closed</em>: when the lock cannot be proven to be held
 * (no backing store, store unreachable, lease expired) {@link #tryAcquire(String, Duration)} must
 * return an empty {@link Optional} rather than an optimistic handle.
 * <p>
 * The default {@link NoOpJobLock} grants every lock and is only safe for single-instance
 * deployments; it is what the framework falls back to when no distributed implementation is
 * configured.
 *
 * @since 1.1.0
 */
public interface JobLock {

	/**
	 * Try to acquire the named lock for at most {@code lease} duration.
	 * @param lockName stable, globally unique job name, e.g. {@code "billing.renewals"}
	 * @param lease    how long the lock stays valid without renewal; must be longer than the job's
	 *                 worst-case runtime, otherwise a slow run lets a second instance start
	 * @return a handle when the lock is held, empty when another instance holds it or the lock
	 *         store could not be reached
	 */
	Optional<JobLockHandle> tryAcquire(String lockName, Duration lease);

	/**
	 * Whether this implementation coordinates across instances.
	 * @return {@code true} for a distributed implementation, {@code false} for {@link NoOpJobLock}
	 */
	default boolean isDistributed() {
		return false;
	}

	/**
	 * Handle over a held lock. Closing releases it; it must be safe to close twice and safe to
	 * close a handle whose lease already expired.
	 */
	interface JobLockHandle extends AutoCloseable {

		/**
		 * Whether the lock is still believed to be held by this instance. Jobs that run longer
		 * than their lease should check this before committing side effects.
		 * @return {@code true} while the lease is valid
		 */
		boolean isHeld();

		/**
		 * Release the lock. Idempotent.
		 */
		@Override
		void close();

	}

}

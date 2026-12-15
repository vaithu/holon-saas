package com.holonplatform.multitenant.job;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Single-JVM {@link JobLock}: it prevents the same job from running twice inside one application
 * context, but it coordinates nothing across instances.
 * <p>
 * This is the framework's default so that scheduled jobs work out of the box in development and in
 * single-instance deployments. It is deliberately <em>not</em> distributed: a deployment with more
 * than one instance must configure a real implementation (a JDBC/Redis backed lock), otherwise
 * every instance runs every job. Modules that ship jobs should log a warning at startup when
 * {@link #isDistributed()} is {@code false} and the application is not marked single-instance.
 *
 * @since 1.1.0
 */
public class NoOpJobLock implements JobLock {

	private final Set<String> held = ConcurrentHashMap.newKeySet();

	@Override
	public Optional<JobLockHandle> tryAcquire(String lockName, Duration lease) {
		Objects.requireNonNull(lockName, "lockName must not be null");
		Objects.requireNonNull(lease, "lease must not be null");
		if (!held.add(lockName)) {
			return Optional.empty();
		}
		return Optional.of(new Handle(lockName));
	}

	@Override
	public boolean isDistributed() {
		return false;
	}

	private final class Handle implements JobLockHandle {

		private final String lockName;
		private volatile boolean open = true;

		private Handle(String lockName) {
			this.lockName = lockName;
		}

		@Override
		public boolean isHeld() {
			return open && held.contains(lockName);
		}

		@Override
		public void close() {
			if (open) {
				open = false;
				held.remove(lockName);
			}
		}

	}

}

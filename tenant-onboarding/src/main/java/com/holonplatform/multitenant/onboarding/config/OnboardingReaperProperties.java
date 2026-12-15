package com.holonplatform.multitenant.onboarding.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Objects;

/**
 * Configuration for the stale-provisioning reaper.
 *
 * <p>Prefix: {@code holon.tenant.onboarding.reaper}.
 *
 * <p>The reaper first attempts to <em>resume</em> tenants that have been in {@code PROVISIONING}
 * longer than {@link #getStaleAfter()}, then frees identifiers of tenants that have remained
 * stuck longer than {@link #getAbandonAfter()} (by default the existing
 * {@code cleanupStaleProvisioning} behaviour, including dropping their schema). A failed resume
 * leaves the row in place and is retried on the next run; only rows older than
 * {@code abandonAfter} are abandoned.
 */
@ConfigurationProperties(prefix = "holon.tenant.onboarding.reaper")
public class OnboardingReaperProperties {

	/** Whether the reaper bean is registered. Default: {@code true}. */
	private boolean enabled = true;

	/** Fixed delay between reaper runs, in milliseconds. Default: 60 seconds. */
	private long fixedDelayMs = 60_000L;

	/** Age after which a PROVISIONING tenant is considered stale and resume is attempted. Default: 30 minutes. */
	private Duration staleAfter = Duration.ofMinutes(30);

	/**
	 * Age after which a still-PROVISIONING tenant is abandoned and its record/schema cleaned up.
	 * Must not be shorter than {@link #staleAfter}; default: 24 hours.
	 */
	private Duration abandonAfter = Duration.ofHours(24);

	/** Job-lock lease for one reaper run. Default: 5 minutes. */
	private Duration lease = Duration.ofMinutes(5);

	public boolean isEnabled() {
		return enabled;
	}

	public void setEnabled(boolean enabled) {
		this.enabled = enabled;
	}

	public long getFixedDelayMs() {
		return fixedDelayMs;
	}

	public void setFixedDelayMs(long fixedDelayMs) {
		this.fixedDelayMs = fixedDelayMs;
	}

	public Duration getStaleAfter() {
		return staleAfter;
	}

	public void setStaleAfter(Duration staleAfter) {
		this.staleAfter = Objects.requireNonNull(staleAfter, "staleAfter must not be null");
		if (staleAfter.isNegative()) {
			throw new IllegalArgumentException("staleAfter must not be negative");
		}
		this.staleAfter = staleAfter;
	}

	public Duration getAbandonAfter() {
		return abandonAfter;
	}

	public void setAbandonAfter(Duration abandonAfter) {
		this.abandonAfter = Objects.requireNonNull(abandonAfter, "abandonAfter must not be null");
		if (abandonAfter.isNegative()) {
			throw new IllegalArgumentException("abandonAfter must not be negative");
		}
		this.abandonAfter = abandonAfter;
	}

	public Duration getLease() {
		return lease;
	}

	public void setLease(Duration lease) {
		this.lease = Objects.requireNonNull(lease, "lease must not be null");
		if (lease.isNegative() || lease.isZero()) {
			throw new IllegalArgumentException("lease must be strictly positive");
		}
		this.lease = lease;
	}
}

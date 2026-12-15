package com.holonplatform.multitenant.onboarding;

import java.time.Instant;
import java.util.Objects;

/**
 * One entry in a tenant's provisioning history — an audit trail of onboarding, resume and
 * stale-reap attempts recorded on the platform tenant record.
 *
 * <p>Persisted as a capped JSON array under
 * {@link com.holonplatform.multitenant.lifecycle.TenantLifecycleAttributes#PROVISIONING_HISTORY}
 * rather than a dedicated platform table, because the framework ships no platform-schema
 * migration and the tenant row already exists (with an attribute map) for the whole lifecycle.
 * Reading the history is available through
 * {@link TenantOnboardingService#provisioningHistory(String)}.
 *
 * @param occurredAt when the entry was recorded
 * @param event      stable event code (see the constants on this class)
 * @param detail     optional human-readable detail (e.g. failure cause), may be {@code null}
 */
public record ProvisioningHistoryEntry(Instant occurredAt, String event, String detail) {

	public static final String PROVISIONING_STARTED = "PROVISIONING_STARTED";
	public static final String PROVISIONING_ACTIVATED = "PROVISIONING_ACTIVATED";
	public static final String PROVISIONING_FAILED = "PROVISIONING_FAILED";
	public static final String RESUME_STARTED = "RESUME_STARTED";
	public static final String RESUME_FAILED = "RESUME_FAILED";
	public static final String STALE_CLEANED = "STALE_CLEANED";

	public ProvisioningHistoryEntry {
		Objects.requireNonNull(occurredAt, "occurredAt must not be null");
		Objects.requireNonNull(event, "event must not be null");
	}

	/** Creates an entry stamped with the current instant. */
	public static ProvisioningHistoryEntry of(String event, String detail) {
		return new ProvisioningHistoryEntry(Instant.now(), event, detail);
	}
}

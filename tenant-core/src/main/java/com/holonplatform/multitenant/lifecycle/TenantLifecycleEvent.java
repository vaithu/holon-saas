package com.holonplatform.multitenant.lifecycle;

import com.holonplatform.multitenant.TenantStatus;
import org.springframework.context.ApplicationEvent;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Platform-level lifecycle event published by the tenant lifecycle/offboarding workflow, for
 * modules such as billing and audit to consume.
 *
 * <p>Like {@link com.holonplatform.multitenant.event.TenantStatusChangedEvent} this is not a
 * {@link com.holonplatform.multitenant.event.TenantScopedEvent}: it is a platform notification
 * about a tenant and listeners run with no tenant bound. Events are published only <em>after</em>
 * the corresponding state change has committed, so a listener never acts on a transition that
 * could still roll back.
 */
public class TenantLifecycleEvent extends ApplicationEvent {

	private static final long serialVersionUID = 1L;

	/** Lifecycle phases that can be announced to other modules. */
	public enum Phase {
		PROVISIONING_STARTED,
		PROVISIONING_COMPLETED,
		PROVISIONING_FAILED,
		PROVISIONING_STALE_RECOVERED,
		SUSPENDING,
		SUSPENDED,
		TERMINATING,
		EXPORTED,
		TERMINATED,
		DISPOSITION_APPLIED,
		PURGED,
		ANONYMISED,
		SCHEMA_DROPPED,
		COMPLETED
	}

	private final String tenantId;
	private final Phase phase;
	private final TenantStatus previousStatus;
	private final TenantStatus newStatus;
	private final Instant occurredAt;
	private final Map<String, String> details;

	public TenantLifecycleEvent(Object source, String tenantId, Phase phase,
			TenantStatus previousStatus, TenantStatus newStatus, Map<String, String> details) {
		this(source, tenantId, phase, previousStatus, newStatus, details, Instant.now());
	}

	public TenantLifecycleEvent(Object source, String tenantId, Phase phase,
			TenantStatus previousStatus, TenantStatus newStatus, Map<String, String> details,
			Instant occurredAt) {
		super(source);
		this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
		this.phase = Objects.requireNonNull(phase, "phase must not be null");
		this.previousStatus = previousStatus;
		this.newStatus = newStatus;
		this.occurredAt = occurredAt != null ? occurredAt : Instant.now();
		this.details = details == null
				? Map.of()
				: Collections.unmodifiableMap(new LinkedHashMap<>(details));
	}

	public String getTenantId() {
		return tenantId;
	}

	public Phase getPhase() {
		return phase;
	}

	/** The {@code TenantStatus} before the change, or {@code null} when not applicable. */
	public TenantStatus getPreviousStatus() {
		return previousStatus;
	}

	/** The {@code TenantStatus} after the change, or {@code null} when the status did not change. */
	public TenantStatus getNewStatus() {
		return newStatus;
	}

	public Instant getOccurredAt() {
		return occurredAt;
	}

	public Map<String, String> getDetails() {
		return details;
	}
}

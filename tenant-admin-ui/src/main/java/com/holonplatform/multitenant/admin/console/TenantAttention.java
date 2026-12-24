package com.holonplatform.multitenant.admin.console;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Optional;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.lifecycle.OffboardingState;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleAttributes;

/**
 * One tenant that is not operating normally, with what is known about it and what an operator can
 * do next.
 *
 * <p>This is a read-only projection of a registry row: everything on it is derived from the tenant's
 * own status and attribute map, so the operations screen can show <em>why</em> a tenant needs
 * attention without a second query per row and without the screen knowing how lifecycle state is
 * stored.
 *
 * <h2>What it does not claim</h2>
 * <p>The projection describes the tenant's recorded state only. It does not know whether a
 * scheduled job is about to change that state, when a job last ran, or whether a purge is
 * overdue - none of that is recorded anywhere the console can read.
 *
 * <p>The bean getters ({@code getTenantId}, {@code getTenant}, {@code getStatus}, {@code getWhy},
 * {@code getSince}) are the columns a list may declare; {@link #kind()} and {@link #next()} are the
 * decisions the row actions are taken from.
 */
public final class TenantAttention {

	/** Why the tenant is on the operations screen; null only for a tenant that is operating normally. */
	public enum Kind {

		/** The tenant is still being provisioned: it is not usable yet. */
		PROVISIONING,

		/** The tenant is blocked by a reversible suspension. */
		SUSPENDED,

		/** Offboarding is under way: the tenant is blocked and its data is on its way out. */
		OFFBOARDING,

		/** The tenant is gone: terminated, or deleted by a failed provisioning. */
		TERMINATED
	}

	/** The one action an operator can take on the row. */
	public enum NextStep {

		/** Resume the interrupted provisioning. */
		RESUME_PROVISIONING,

		/** Reactivate the suspended tenant. */
		ACTIVATE,

		/** Resume the interrupted termination. */
		RESUME_TERMINATION,

		/** Nothing can be done from this screen: the state is terminal, or the record cannot be read. */
		NONE
	}

	private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'",
			Locale.ROOT);

	private final String tenantId;
	private final String tenant;
	private final TenantStatus status;
	private final Kind kind;
	private final String why;
	private final String since;
	private final NextStep next;

	private TenantAttention(String tenantId, String tenant, TenantStatus status, Kind kind, String why, String since,
			NextStep next) {
		this.tenantId = tenantId;
		this.tenant = tenant;
		this.status = status;
		this.kind = kind;
		this.why = why;
		this.since = since;
		this.next = next;
	}

	/**
	 * Reads one registry row as an attention row.
	 *
	 * <p>A record whose stored lifecycle values cannot be parsed is reported as such instead of
	 * failing the whole screen: the platform parsers fail closed, and an operator has to see the
	 * tenant that cannot be read. No action is offered for such a row.
	 */
	public static TenantAttention of(TenantDetails tenant) {
		String id = tenant.getTenantId();
		String name = tenant.getName() != null && !tenant.getName().isBlank() ? tenant.getName() : id;
		TenantStatus status = tenant.getStatus();
		try {
			return read(tenant, id, name, status);
		} catch (RuntimeException e) {
			// The stored values are corrupt or unreadable: say so rather than guess a state.
			String message = e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName()
					: e.getMessage();
			return new TenantAttention(id, name, status, kindOf(status),
					"The recorded lifecycle state could not be read: " + message, when(tenant), NextStep.NONE);
		}
	}

	private static TenantAttention read(TenantDetails tenant, String id, String name, TenantStatus status) {
		Optional<OffboardingState> lifecycle = TenantLifecycleAttributes.stateOf(tenant);
		if (status == TenantStatus.PROVISIONING) {
			return new TenantAttention(id, name, status, Kind.PROVISIONING,
					"Provisioning has not finished: the tenant cannot be used yet.",
					when(tenant, TenantLifecycleAttributes.PROVISIONING_STARTED_AT), NextStep.RESUME_PROVISIONING);
		}
		if (status == TenantStatus.SUSPENDED) {
			boolean offboarding = lifecycle.isPresent() && lifecycle.get() != OffboardingState.ACTIVE;
			if (offboarding) {
				OffboardingState state = lifecycle.get();
				String failure = tenant.getAttributes().get(TenantLifecycleAttributes.FAILURE);
				String stage = TenantLifecycleAttributes.stageOf(tenant).name();
				String why = "Offboarding is under way: " + state + ", stage " + stage + "."
						+ (failure == null || failure.isBlank() ? "" : " Last failure: " + failure);
				NextStep next = state == OffboardingState.TERMINATING ? NextStep.RESUME_TERMINATION : NextStep.NONE;
				return new TenantAttention(id, name, status, Kind.OFFBOARDING, why,
						when(tenant, TenantLifecycleAttributes.SUSPENDED_AT, TenantLifecycleAttributes.REQUESTED_AT),
					next);
			}
			String reason = tenant.getAttributes().get(TenantSuspensionAttributes.REASON);
			String why = reason == null || reason.isBlank() ? "Suspended; no reason was recorded."
					: "Suspended: " + reason;
			return new TenantAttention(id, name, status, Kind.SUSPENDED, why,
					when(tenant, TenantSuspensionAttributes.AT), NextStep.ACTIVATE);
		}
		if (status == TenantStatus.DELETED) {
			boolean tombstoned = TenantLifecycleAttributes.isTombstoned(tenant);
			String purgeAfter = tenant.getAttributes().get(TenantLifecycleAttributes.PURGE_AFTER);
			String why = tombstoned
					? "Terminated and tombstoned"
							+ (purgeAfter == null || purgeAfter.isBlank() ? "." : "; its data is purged after " + purgeAfter + ".")
					: "Deleted; no tombstone was recorded, so the record cannot say how it was removed.";
			return new TenantAttention(id, name, status, Kind.TERMINATED, why,
					when(tenant, TenantLifecycleAttributes.TERMINATED_AT, TenantLifecycleAttributes.TOMBSTONED_AT),
					NextStep.NONE);
		}
		// An active tenant does not need attention: the service never asks for one, and a caller
		// that does gets a row that says so instead of an invented reason.
		return new TenantAttention(id, name, status, null, "The tenant is operating normally.", "—", NextStep.NONE);
	}

	/** The kind a status implies; null for a tenant that is operating normally. */
	private static Kind kindOf(TenantStatus status) {
		return switch (status) {
			case PROVISIONING -> Kind.PROVISIONING;
			case SUSPENDED -> Kind.SUSPENDED;
			case DELETED -> Kind.TERMINATED;
			default -> null;
		};
	}

	/**
	 * The first recorded instant among {@code keys}, formatted for an operator, or an em dash when
	 * none of them was recorded. Several keys are tried in order because the state a tenant is in
	 * may have been recorded by more than one step of the workflow.
	 */
	private static String when(TenantDetails tenant, String... keys) {
		for (String key : keys) {
			if (key == null) {
				continue;
			}
			Optional<Instant> instant = TenantLifecycleAttributes.instantOf(tenant, key);
			if (instant.isPresent()) {
				return format(instant.get());
			}
		}
		return "—";
	}

	private static String format(Instant instant) {
		return WHEN.format(instant.atOffset(ZoneOffset.UTC));
	}

	// ── the columns a list may declare ─────────────────────────────────────────────────────

	public String getTenantId() {
		return tenantId;
	}

	/** The name an operator reads: the display name, falling back to the id. */
	public String getTenant() {
		return tenant;
	}

	public TenantStatus getStatus() {
		return status;
	}

	/** What is known about why the tenant is not operating normally. */
	public String getWhy() {
		return why;
	}

	/** When the state was recorded, in UTC, or an em dash when nothing was recorded. */
	public String getSince() {
		return since;
	}

	// ── the decisions the row actions are taken from ───────────────────────────────────────

	public Kind kind() {
		return kind;
	}

	public NextStep next() {
		return next;
	}

	@Override
	public String toString() {
		return "TenantAttention[" + tenantId + ", " + kind + ", " + next + "]";
	}
}

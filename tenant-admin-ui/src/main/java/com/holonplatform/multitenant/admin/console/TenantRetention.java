package com.holonplatform.multitenant.admin.console;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Optional;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.lifecycle.DataDisposition;
import com.holonplatform.multitenant.lifecycle.OffboardingStage;
import com.holonplatform.multitenant.lifecycle.OffboardingState;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleAttributes;

/**
 * One tombstoned tenant, with what its record says about the data it left behind.
 *
 * <p>The question this answers is the one a retention review starts from: whose data is still
 * held, until when, and how far the disposition got. Everything is read from the tenant's own
 * lifecycle record - the same record the offboarding reconciler advances - so the screen reports
 * what the platform recorded and nothing else.
 *
 * <h2>What it does not claim</h2>
 * <p>It cannot say when the reaper will next run, whether an export file written at termination
 * still exists on disk, or whether data outside the platform's own tables was erased: none of that
 * is recorded on the tenant.
 *
 * <p>The bean getters are the columns a list may declare; {@link #state()} is what a row's tone
 * and its actions are decided from.
 */
public final class TenantRetention {

	/** How far the disposition of a tombstoned tenant's data has got. */
	public enum State {

		/** The retention window has not elapsed: the data is kept on purpose. */
		RETENTION_RUNNING,

		/** The retention window has elapsed and the disposition has not been applied yet. */
		RETENTION_ELAPSED,

		/** Deletion or anonymisation has been applied; the remaining steps are still to come. */
		DISPOSITION_APPLIED,

		/** Every offboarding step is done. */
		COMPLETED,

		/** The last step the platform attempted failed. */
		FAILED,

		/** The record does not say, or cannot be read. */
		UNKNOWN
	}

	private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'",
			Locale.ROOT);

	private final String tenantId;
	private final String tenant;
	private final String terminatedAt;
	private final String purgeAfter;
	private final String disposition;
	private final String summary;
	private final State state;

	private TenantRetention(String tenantId, String tenant, String terminatedAt, String purgeAfter, String disposition,
			String summary, State state) {
		this.tenantId = tenantId;
		this.tenant = tenant;
		this.terminatedAt = terminatedAt;
		this.purgeAfter = purgeAfter;
		this.disposition = disposition;
		this.summary = summary;
		this.state = state;
	}

	/** Reads the row as of now. */
	public static TenantRetention of(TenantDetails tenant) {
		return of(tenant, Instant.now());
	}

	/**
	 * Reads the row as of {@code now}.
	 *
	 * <p>A record whose stored values cannot be parsed is reported as unreadable rather than
	 * failing the screen: the platform parsers fail closed, and an operator has to see the tenant
	 * whose record cannot be read.
	 */
	public static TenantRetention of(TenantDetails tenant, Instant now) {
		String id = tenant.getTenantId();
		// A tombstone scrubs the tenant's own fields, so the id is often all that is left to read.
		String name = tenant.getName() != null && !tenant.getName().isBlank() ? tenant.getName() : id;
		try {
			return read(tenant, id, name, now);
		} catch (RuntimeException e) {
			String message = e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName()
					: e.getMessage();
			// The dates are read defensively: one corrupt value must not turn the fallback that
			// reports it into a second failure.
			return new TenantRetention(id, name, whenOrDash(tenant, TenantLifecycleAttributes.TERMINATED_AT),
					whenOrDash(tenant, TenantLifecycleAttributes.PURGE_AFTER), "—",
					"The record could not be read: " + message, State.UNKNOWN);
		}
	}

	private static TenantRetention read(TenantDetails tenant, String id, String name, Instant now) {
		OffboardingStage stage = TenantLifecycleAttributes.stageOf(tenant);
		DataDisposition disposition = TenantLifecycleAttributes.dispositionOf(tenant);
		Optional<Instant> purgeAfter = TenantLifecycleAttributes.instantOf(tenant, TenantLifecycleAttributes.PURGE_AFTER);
		String failure = tenant.getAttributes().get(TenantLifecycleAttributes.FAILURE);
		boolean tombstoned = TenantLifecycleAttributes.isTombstoned(tenant);
		Optional<OffboardingState> lifecycle = TenantLifecycleAttributes.stateOf(tenant);

		String dispositionLabel = label(disposition);
		String dispositionWord = disposition.name().toLowerCase(Locale.ROOT);
		State state;
		String summary;
		if (failure != null && !failure.isBlank()) {
			state = State.FAILED;
			summary = "The last step failed: " + failure;
		} else if (stage == OffboardingStage.COMPLETED) {
			state = State.COMPLETED;
			summary = "Offboarding complete; the record is kept as evidence.";
		} else if (stage.isAtLeast(OffboardingStage.DISPOSITION_APPLIED)) {
			state = State.DISPOSITION_APPLIED;
			summary = disposition == DataDisposition.ANONYMISE
					? "Data anonymised; the remaining steps are still to come."
					: "Data erased; dropping the tenant schema is still to come.";
		} else if (purgeAfter.isEmpty()) {
			state = State.UNKNOWN;
			summary = "No retention deadline is recorded, so nothing says when the data goes.";
		} else if (now.isBefore(purgeAfter.get())) {
			state = State.RETENTION_RUNNING;
			summary = "Kept until " + format(purgeAfter.get()) + " ("
					+ retention(TenantLifecycleAttributes.retentionOf(tenant)) + ", " + dispositionWord + ").";
		} else {
			state = State.RETENTION_ELAPSED;
			summary = "Retention ended " + format(purgeAfter.get()) + "; awaiting the reaper (" + dispositionWord
					+ ").";
		}
		if (!tombstoned && lifecycle.orElse(OffboardingState.ACTIVE) != OffboardingState.TERMINATED) {
			// The service asks for tombstoned tenants only; a caller that hands over anything else
			// gets a row that says so instead of a retention story it cannot support.
			state = State.UNKNOWN;
			summary = "Not tombstoned, so the record says nothing about retention.";
		}
		return new TenantRetention(id, name, when(tenant, TenantLifecycleAttributes.TERMINATED_AT),
				purgeAfter.map(TenantRetention::format).orElse("—"), dispositionLabel, summary, state);
	}

	/** A retention window an operator can read: whole days when it is one, hours otherwise. */
	private static String retention(Duration duration) {
		if (duration.isZero()) {
			return "no";
		}
		long days = duration.toDays();
		if (days > 0 && duration.minusDays(days).isZero()) {
			return days + (days == 1 ? " day" : " days");
		}
		long hours = duration.toHours();
		return hours + (hours == 1 ? " hour" : " hours");
	}

	private static String when(TenantDetails tenant, String key) {
		return TenantLifecycleAttributes.instantOf(tenant, key).map(TenantRetention::format).orElse("—");
	}

	/** The recorded instant, or an em dash when the stored value cannot be parsed. */
	private static String whenOrDash(TenantDetails tenant, String key) {
		try {
			return when(tenant, key);
		} catch (RuntimeException e) {
			return "—";
		}
	}

	private static String format(Instant instant) {
		return WHEN.format(instant.atOffset(ZoneOffset.UTC));
	}

	private static String label(Enum<?> value) {
		String lower = value.name().toLowerCase(Locale.ROOT);
		return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
	}

	// ── the columns a list may declare ─────────────────────────────────────────────────────

	public String getTenantId() {
		return tenantId;
	}

	/** The name an operator reads; the id when the tombstone scrubbed the display name. */
	public String getTenant() {
		return tenant;
	}

	/** When the tenant was terminated, in UTC, or an em dash. */
	public String getTerminatedAt() {
		return terminatedAt;
	}

	/** When the retention window ends, in UTC, or an em dash. */
	public String getPurgeAfter() {
		return purgeAfter;
	}

	/** What happens to the data: delete or anonymise. */
	public String getDisposition() {
		return disposition;
	}

	/** What the record says about the data, in one sentence. */
	public String getSummary() {
		return summary;
	}

	// ── what a row's tone and actions are decided from ────────────────────────────────────

	/** The state as a column may declare it; the tone of a row is read from it. */
	public State getState() {
		return state;
	}

	public State state() {
		return state;
	}

	@Override
	public String toString() {
		return "TenantRetention[" + tenantId + ", " + state + "]";
	}
}

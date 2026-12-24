package com.holonplatform.multitenant.admin.console;

import java.util.Objects;

/**
 * One quota of one tenant: what it limits, what is used, and how that compares with the limit.
 *
 * <p>The platform evaluates a quota against the tenant's plan and reports usage through the
 * providers an application registered. This is what the console shows, and it names no quota type,
 * so a screen that renders it never loads the quota module.
 *
 * <h2>What it does not claim</h2>
 * <p>Usage is what the quota service answered when the row was read. It is served from a
 * short-lived cache, a quota with no usage provider reads zero, and a shared admission ledger can
 * drift until the reconciliation job repairs it - none of which the console can see.
 */
public final class QuotaSummary {

	/** How the usage compares with the limit. */
	public enum State {

		/** Usage is below the limit. */
		WITHIN_LIMIT,

		/** Usage has reached the limit: the platform refuses the next unit. */
		AT_LIMIT,

		/** The plan sets no limit for this quota. */
		UNLIMITED,

		/** No limit is configured for the tenant's plan. */
		NOT_CONFIGURED,

		/** The quota could not be evaluated. */
		UNREADABLE
	}

	private final String key;
	private final String description;
	private final long usage;
	private final long limit;
	private final State state;
	private final String detail;

	private QuotaSummary(String key, String description, long usage, long limit, State state, String detail) {
		this.key = key;
		this.description = description;
		this.usage = usage;
		this.limit = limit;
		this.state = state;
		this.detail = detail;
	}

	/**
	 * A quota the platform evaluated.
	 *
	 * @param key         the quota key, as the platform's own definition declares it
	 * @param description what the quota limits
	 * @param usage       the usage the platform reported
	 * @param limit       the limit for the tenant's plan; negative means unlimited
	 * @param unlimited   whether the plan sets no limit
	 * @param exceeded    whether the platform considers the quota reached
	 */
	public static QuotaSummary of(String key, String description, long usage, long limit, boolean unlimited,
			boolean exceeded) {
		Objects.requireNonNull(key, "key must not be null");
		long used = Math.max(0L, usage);
		if (unlimited || limit < 0) {
			return new QuotaSummary(key, description, used, -1L, State.UNLIMITED,
					used + " used; the plan sets no limit.");
		}
		// The platform's own verdict decides the state; the arithmetic is only a second guard
		// against a caller that reports a usage at or above the limit as not exceeded.
		boolean reached = exceeded || used >= limit;
		String detail;
		if (used > limit) {
			// A lowered limit can leave a tenant above it: the platform keeps refusing new units
			// and the row says by how much, rather than showing a usage that fits.
			detail = used + " of " + limit + " used; over the limit by " + (used - limit) + ".";
		} else if (reached) {
			detail = used + " of " + limit + " used; the limit is reached.";
		} else {
			detail = used + " of " + limit + " used; " + (limit - used) + " left.";
		}
		return new QuotaSummary(key, description, used, limit, reached ? State.AT_LIMIT : State.WITHIN_LIMIT, detail);
	}

	/**
	 * A quota whose definition has no limit for the tenant's plan. The platform's default policy
	 * refuses to evaluate such a quota at all, so it is reported as unconfigured rather than as
	 * unlimited: the two are different mistakes and an operator has to see which one it is.
	 */
	public static QuotaSummary notConfigured(String key, String description, String plan) {
		Objects.requireNonNull(key, "key must not be null");
		return new QuotaSummary(key, description, 0L, -1L, State.NOT_CONFIGURED,
				"No limit is configured for the " + plan + " plan.");
	}

	/** A quota the platform could not evaluate; {@code message} says why. */
	public static QuotaSummary unreadable(String key, String description, String message) {
		Objects.requireNonNull(key, "key must not be null");
		String reason = message == null || message.isBlank() ? "no reason was given" : message;
		return new QuotaSummary(key, description, 0L, -1L, State.UNREADABLE,
				"The quota could not be read: " + reason);
	}

	// ── what a screen reads ────────────────────────────────────────────────────────────────

	/** The quota key, as the platform's definition declares it. */
	public String getKey() {
		return key;
	}

	/** What the quota limits, or null when the platform's key carries no description. */
	public String getDescription() {
		return description;
	}

	/** The label an operator reads: the description, falling back to the key. */
	public String getLabel() {
		return description == null || description.isBlank() ? key : description;
	}

	/** The usage the platform reported; zero when the quota was not evaluated. */
	public long getUsage() {
		return usage;
	}

	/** The limit for the tenant's plan, or -1 when there is none. */
	public long getLimit() {
		return limit;
	}

	/** How much of the limit is used, 0-100; zero when there is no limit to compare with. */
	public int getPercentUsed() {
		if (limit <= 0) {
			return 0;
		}
		return (int) Math.min(100L, Math.round(usage * 100.0 / limit));
	}

	/** What the record says about the quota, in one sentence. */
	public String getDetail() {
		return detail;
	}

	/** The state as a column may declare it. */
	public State getState() {
		return state;
	}

	public State state() {
		return state;
	}

	@Override
	public String toString() {
		return "QuotaSummary[" + key + ", " + state + "]";
	}
}

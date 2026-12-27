package com.holonplatform.multitenant.admin.console;

import java.util.Objects;

/**
 * The limit one quota sets for one plan - what an upgrade would change, before anything is
 * switched.
 *
 * <p>A quota with no limit configured for the plan is reported as such rather than left out: a plan
 * that does not configure a quota is a configuration gap an operator has to see, and the platform
 * refuses to evaluate such a quota rather than treating it as unlimited.
 */
public final class QuotaLimitSummary {

	private final String key;
	private final String description;
	private final long limit;
	private final boolean configured;

	private QuotaLimitSummary(String key, String description, long limit, boolean configured) {
		this.key = key;
		this.description = description;
		this.limit = limit;
		this.configured = configured;
	}

	/** A quota the plan configures; a negative limit means the plan sets none. */
	public static QuotaLimitSummary of(String key, String description, long limit) {
		Objects.requireNonNull(key, "key must not be null");
		return new QuotaLimitSummary(key, description, limit, true);
	}

	/** A quota the plan does not configure at all. */
	public static QuotaLimitSummary notConfigured(String key, String description) {
		Objects.requireNonNull(key, "key must not be null");
		return new QuotaLimitSummary(key, description, -1L, false);
	}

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

	/** The limit for the plan; negative means unlimited. */
	public long getLimit() {
		return limit;
	}

	/** Whether the plan configures this quota at all. */
	public boolean isConfigured() {
		return configured;
	}

	/** Whether the plan configures the quota and sets no limit on it. */
	public boolean isUnlimited() {
		return configured && limit < 0;
	}

	/** The limit as an operator reads it. */
	public String getLimitText() {
		if (!configured) {
			return "Not configured for this plan";
		}
		return limit < 0 ? "Unlimited" : Long.toString(limit);
	}

	@Override
	public String toString() {
		return "QuotaLimitSummary[" + key + ", " + getLimitText() + "]";
	}
}

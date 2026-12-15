package com.holonplatform.multitenant.plan;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Per-tenant overrides applied on top of a {@link TenantPlan} definition by
 * {@link PlanCatalogue#resolvePlan(String, com.holonplatform.multitenant.TenantPlan)}.
 *
 * <p>Overrides are deliberately explicit rather than a replacement: a tenant keeps everything
 * its plan grants and the override adds, removes or replaces individual entries. That keeps a
 * plan upgrade (billing changing the subscription) from silently wiping a negotiated
 * per-tenant quota.
 */
public final class TenantPlanOverride {

	private final Set<String> featuresAdded;
	private final Set<String> featuresRemoved;
	private final Map<String, Long> quotaOverrides;
	private final Map<String, Long> rateLimitOverrides;

	private TenantPlanOverride(Builder builder) {
		this.featuresAdded = Collections.unmodifiableSet(new LinkedHashSet<>(builder.featuresAdded));
		this.featuresRemoved = Collections.unmodifiableSet(new LinkedHashSet<>(builder.featuresRemoved));
		this.quotaOverrides = Collections.unmodifiableMap(new LinkedHashMap<>(builder.quotaOverrides));
		this.rateLimitOverrides = Collections.unmodifiableMap(new LinkedHashMap<>(builder.rateLimitOverrides));
	}

	public Set<String> featuresAdded() {
		return featuresAdded;
	}

	public Set<String> featuresRemoved() {
		return featuresRemoved;
	}

	public Map<String, Long> quotaOverrides() {
		return quotaOverrides;
	}

	public Map<String, Long> rateLimitOverrides() {
		return rateLimitOverrides;
	}

	public boolean isEmpty() {
		return featuresAdded.isEmpty() && featuresRemoved.isEmpty()
				&& quotaOverrides.isEmpty() && rateLimitOverrides.isEmpty();
	}

	public static TenantPlanOverride empty() {
		return builder().build();
	}

	public static Builder builder() {
		return new Builder();
	}

	/**
	 * Fluent builder for {@link TenantPlanOverride}.
	 */
	public static final class Builder {

		private final Set<String> featuresAdded = new LinkedHashSet<>();
		private final Set<String> featuresRemoved = new LinkedHashSet<>();
		private final Map<String, Long> quotaOverrides = new LinkedHashMap<>();
		private final Map<String, Long> rateLimitOverrides = new LinkedHashMap<>();

		public Builder addFeature(String featureKey) {
			Objects.requireNonNull(featureKey, "featureKey must not be null");
			if (!featureKey.isBlank()) {
				this.featuresAdded.add(featureKey);
				this.featuresRemoved.remove(featureKey);
			}
			return this;
		}

		public Builder removeFeature(String featureKey) {
			Objects.requireNonNull(featureKey, "featureKey must not be null");
			if (!featureKey.isBlank()) {
				this.featuresRemoved.add(featureKey);
				this.featuresAdded.remove(featureKey);
			}
			return this;
		}

		public Builder quota(String quotaKey, long value) {
			Objects.requireNonNull(quotaKey, "quotaKey must not be null");
			if (value < 0) {
				throw new IllegalArgumentException("quota value must not be negative: " + value);
			}
			this.quotaOverrides.put(quotaKey, value);
			return this;
		}

		public Builder rateLimit(String rateLimitKey, long value) {
			Objects.requireNonNull(rateLimitKey, "rateLimitKey must not be null");
			if (value < 0) {
				throw new IllegalArgumentException("rate-limit value must not be negative: " + value);
			}
			this.rateLimitOverrides.put(rateLimitKey, value);
			return this;
		}

		public TenantPlanOverride build() {
			return new TenantPlanOverride(this);
		}
	}
}

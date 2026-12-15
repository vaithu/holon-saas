package com.holonplatform.multitenant.plan;

import com.holonplatform.multitenant.TenantPlan;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Immutable description of everything a single {@link TenantPlan} entitles a tenant to:
 * feature keys, quota values and rate limits.
 *
 * <p>This is the value type stored in, and returned by,
 * {@link com.holonplatform.multitenant.plan.PlanCatalogue}. Quota and rate-limit keys are plain
 * strings because their ownership lives in the modules that enforce them
 * ({@code tenant-quotas}, {@code tenant-limits}); the catalogue deliberately does not depend on
 * those modules (it sits in {@code tenant-core}, which they depend on).
 *
 * <p>A missing key is not a wildcard: {@link #quota(String)} and {@link #rateLimit(String)}
 * return {@link Optional#empty()} and callers must fail closed rather than inventing a value.
 */
public final class PlanDefinition {

	private final TenantPlan plan;
	private final String displayName;
	private final Set<String> features;
	private final Map<String, Long> quotas;
	private final Map<String, Long> rateLimits;

	private PlanDefinition(Builder builder) {
		this.plan = builder.plan;
		this.displayName = builder.displayName != null ? builder.displayName : builder.plan.name();
		this.features = Collections.unmodifiableSet(new LinkedHashSet<>(builder.features));
		this.quotas = Collections.unmodifiableMap(new LinkedHashMap<>(builder.quotas));
		this.rateLimits = Collections.unmodifiableMap(new LinkedHashMap<>(builder.rateLimits));
	}

	/**
	 * The plan this definition describes.
	 */
	public TenantPlan plan() {
		return plan;
	}

	/**
	 * Human-readable label for display; defaults to the enum constant name.
	 */
	public String displayName() {
		return displayName;
	}

	/**
	 * Immutable set of feature keys included in this plan.
	 */
	public Set<String> features() {
		return features;
	}

	/**
	 * Immutable map of quota key to numeric limit.
	 */
	public Map<String, Long> quotas() {
		return quotas;
	}

	/**
	 * Immutable map of rate-limit key to numeric limit (units are defined by the owning module).
	 */
	public Map<String, Long> rateLimits() {
		return rateLimits;
	}

	/**
	 * Returns {@code true} when the named feature is included in this definition.
	 */
	public boolean includesFeature(String featureKey) {
		return featureKey != null && features.contains(featureKey);
	}

	/**
	 * Returns the configured quota value, or empty when this plan sets none for the key.
	 */
	public Optional<Long> quota(String quotaKey) {
		return quotaKey == null ? Optional.empty() : Optional.ofNullable(quotas.get(quotaKey));
	}

	/**
	 * Returns the configured rate-limit value, or empty when this plan sets none for the key.
	 */
	public Optional<Long> rateLimit(String rateLimitKey) {
		return rateLimitKey == null ? Optional.empty() : Optional.ofNullable(rateLimits.get(rateLimitKey));
	}

	/**
	 * Starts a builder for a definition of {@code plan}.
	 */
	public static Builder builder(TenantPlan plan) {
		return new Builder(plan);
	}

	@Override
	public boolean equals(Object o) {
		if (this == o) {
			return true;
		}
		if (!(o instanceof PlanDefinition that)) {
			return false;
		}
		return plan == that.plan
				&& Objects.equals(displayName, that.displayName)
				&& Objects.equals(features, that.features)
				&& Objects.equals(quotas, that.quotas)
				&& Objects.equals(rateLimits, that.rateLimits);
	}

	@Override
	public int hashCode() {
		return Objects.hash(plan, displayName, features, quotas, rateLimits);
	}

	@Override
	public String toString() {
		return "PlanDefinition[plan=" + plan + ", displayName=" + displayName + ", features=" + features
				+ ", quotas=" + quotas + ", rateLimits=" + rateLimits + "]";
	}

	/**
	 * Fluent builder for {@link PlanDefinition}.
	 */
	public static final class Builder {

		private final TenantPlan plan;
		private String displayName;
		private final Set<String> features = new LinkedHashSet<>();
		private final Map<String, Long> quotas = new LinkedHashMap<>();
		private final Map<String, Long> rateLimits = new LinkedHashMap<>();

		private Builder(TenantPlan plan) {
			this.plan = Objects.requireNonNull(plan, "plan must not be null");
		}

		public Builder displayName(String displayName) {
			this.displayName = displayName;
			return this;
		}

		/** Replaces the feature set. */
		public Builder features(Set<String> features) {
			this.features.clear();
			if (features != null) {
				features.forEach(this::feature);
			}
			return this;
		}

		public Builder feature(String featureKey) {
			Objects.requireNonNull(featureKey, "featureKey must not be null");
			if (!featureKey.isBlank()) {
				this.features.add(featureKey);
			}
			return this;
		}

		/** Replaces the quota map. */
		public Builder quotas(Map<String, Long> quotas) {
			this.quotas.clear();
			if (quotas != null) {
				quotas.forEach(this::quota);
			}
			return this;
		}

		public Builder quota(String quotaKey, long value) {
			Objects.requireNonNull(quotaKey, "quotaKey must not be null");
			if (value < 0) {
				throw new IllegalArgumentException("quota value must not be negative: " + value);
			}
			this.quotas.put(quotaKey, value);
			return this;
		}

		/** Replaces the rate-limit map. */
		public Builder rateLimits(Map<String, Long> rateLimits) {
			this.rateLimits.clear();
			if (rateLimits != null) {
				rateLimits.forEach(this::rateLimit);
			}
			return this;
		}

		public Builder rateLimit(String rateLimitKey, long value) {
			Objects.requireNonNull(rateLimitKey, "rateLimitKey must not be null");
			if (value < 0) {
				throw new IllegalArgumentException("rate-limit value must not be negative: " + value);
			}
			this.rateLimits.put(rateLimitKey, value);
			return this;
		}

		public PlanDefinition build() {
			return new PlanDefinition(this);
		}
	}
}

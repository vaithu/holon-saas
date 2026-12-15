package com.holonplatform.multitenant.plan;

import com.holonplatform.multitenant.TenantPlan;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Default, thread-safe {@link PlanCatalogue}.
 *
 * <p>{@link #withTenantPlanDefaults()} seeds the catalogue with one definition per
 * {@link TenantPlan}, taking each plan's default feature set from
 * {@link TenantPlan#defaultFeatures()}. Quota values and rate limits start empty because their
 * keys are defined by the enforcing modules; applications (or those modules) register concrete
 * values with {@link #setPlan(PlanDefinition)} or per-tenant overrides with
 * {@link #setTenantOverride(String, TenantPlanOverride)}.
 *
 * <p>Mutation is intended for startup configuration. The maps are concurrent, so a late
 * configuration change is visible without a race, but callers should configure the catalogue
 * before serving traffic.
 */
public class DefaultPlanCatalogue implements PlanCatalogue {

	private final Map<TenantPlan, PlanDefinition> plans = new ConcurrentHashMap<>();
	private final Map<String, TenantPlanOverride> tenantOverrides = new ConcurrentHashMap<>();

	/**
	 * Creates an empty catalogue. Every plan resolves to an empty definition until
	 * {@link #setPlan(PlanDefinition)} is called.
	 */
	public DefaultPlanCatalogue() {
	}

	/**
	 * Creates a catalogue pre-populated with the supplied plans and tenant overrides.
	 */
	public DefaultPlanCatalogue(Map<TenantPlan, PlanDefinition> plans,
			Map<String, TenantPlanOverride> tenantOverrides) {
		if (plans != null) {
			// Map.forEach passes (key, value); setPlan takes the definition alone.
			plans.forEach((plan, definition) -> setPlan(definition));
		}
		if (tenantOverrides != null) {
			tenantOverrides.forEach(this::setTenantOverride);
		}
	}

	/**
	 * Creates a catalogue containing a definition for every {@link TenantPlan}, carrying that
	 * plan's {@link TenantPlan#defaultFeatures()}. Quota and rate-limit maps are empty and can be
	 * filled in with {@link #setPlan(PlanDefinition)}.
	 */
	public static DefaultPlanCatalogue withTenantPlanDefaults() {
		DefaultPlanCatalogue catalogue = new DefaultPlanCatalogue();
		for (TenantPlan plan : TenantPlan.values()) {
			catalogue.setPlan(PlanDefinition.builder(plan)
					.displayName(plan.name())
					.features(plan.defaultFeatures())
					.build());
		}
		return catalogue;
	}

	/**
	 * Registers or replaces the base definition for its plan.
	 */
	public void setPlan(PlanDefinition definition) {
		Objects.requireNonNull(definition, "definition must not be null");
		plans.put(definition.plan(), definition);
	}

	/**
	 * Registers or replaces the per-tenant override for {@code tenantId}.
	 */
	public void setTenantOverride(String tenantId, TenantPlanOverride override) {
		Objects.requireNonNull(tenantId, "tenantId must not be null");
		Objects.requireNonNull(override, "override must not be null");
		tenantOverrides.put(tenantId, override);
	}

	/**
	 * Removes the per-tenant override, if present, so the tenant falls back to its plan defaults.
	 */
	public void removeTenantOverride(String tenantId) {
		Objects.requireNonNull(tenantId, "tenantId must not be null");
		tenantOverrides.remove(tenantId);
	}

	@Override
	public Optional<PlanDefinition> findPlan(TenantPlan plan) {
		Objects.requireNonNull(plan, "plan must not be null");
		return Optional.ofNullable(plans.get(plan));
	}

	@Override
	public PlanDefinition resolvePlan(String tenantId, TenantPlan plan) {
		Objects.requireNonNull(plan, "plan must not be null");
		PlanDefinition base = plans.get(plan);
		if (base == null) {
			// Fail closed: an unconfigured plan grants nothing.
			base = PlanDefinition.builder(plan).displayName(plan.name()).build();
		}
		if (tenantId == null) {
			return base;
		}
		TenantPlanOverride override = tenantOverrides.get(tenantId);
		if (override == null || override.isEmpty()) {
			return base;
		}
		Set<String> features = new LinkedHashSet<>(base.features());
		features.addAll(override.featuresAdded());
		features.removeAll(override.featuresRemoved());
		Map<String, Long> quotas = new LinkedHashMap<>(base.quotas());
		quotas.putAll(override.quotaOverrides());
		Map<String, Long> rateLimits = new LinkedHashMap<>(base.rateLimits());
		rateLimits.putAll(override.rateLimitOverrides());
		return PlanDefinition.builder(plan)
				.displayName(base.displayName())
				.features(features)
				.quotas(quotas)
				.rateLimits(rateLimits)
				.build();
	}
}

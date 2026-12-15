package com.holonplatform.multitenant.plan;

import com.holonplatform.multitenant.TenantPlan;

import java.util.Optional;

/**
 * Single source of truth for plan entitlements: which features, quota values and rate limits
 * a {@link TenantPlan} grants — and any per-tenant overrides on top of it.
 *
 * <p>This is the framework's plan/entitlement catalogue. Billing, quota and rate-limit modules
 * read it; they must not maintain a second copy of plan data. The default implementation is
 * {@link DefaultPlanCatalogue}, registered as a bean by
 * {@link PlanCatalogueAutoConfiguration} unless the application declares its own
 * {@link PlanCatalogue} bean.
 *
 * <h2>Fail-closed contract</h2>
 * <p>An unknown plan or an unset key is never guessed: {@link #findPlan(TenantPlan)} returns
 * {@link Optional#empty()} and {@link PlanDefinition#quota(String)} /
 * {@link PlanDefinition#rateLimit(String)} return {@link Optional#empty()}. Callers must refuse
 * the operation or apply their own documented safe default rather than treating absence as
 * "unlimited".
 */
public interface PlanCatalogue {

	/**
	 * Returns the base definition configured for {@code plan}, without tenant overrides.
	 *
	 * @param plan the plan; must not be null
	 * @return the configured definition, or empty when this catalogue knows nothing about the plan
	 */
	Optional<PlanDefinition> findPlan(TenantPlan plan);

	/**
	 * Resolves the effective definition for a tenant: the base plan definition with the
	 * tenant's {@link TenantPlanOverride} (if any) applied.
	 *
	 * <p>When no definition is configured for the plan, the returned definition has no features,
	 * quotas or rate limits (fail closed) rather than throwing; the tenant still has a plan value
	 * on its record, and an unconfigured plan must grant nothing.
	 *
	 * @param tenantId the tenant identifier, or {@code null} for the base plan (no overrides)
	 * @param plan     the tenant's current plan; must not be null
	 * @return the effective definition; never null
	 */
	PlanDefinition resolvePlan(String tenantId, TenantPlan plan);

	/**
	 * Returns the effective quota value for the tenant, or empty if none is configured.
	 */
	default Optional<Long> quotaLimit(String tenantId, TenantPlan plan, String quotaKey) {
		return resolvePlan(tenantId, plan).quota(quotaKey);
	}

	/**
	 * Returns the effective rate-limit value for the tenant, or empty if none is configured.
	 */
	default Optional<Long> rateLimit(String tenantId, TenantPlan plan, String rateLimitKey) {
		return resolvePlan(tenantId, plan).rateLimit(rateLimitKey);
	}

	/**
	 * Returns {@code true} when the feature is effectively included for the tenant.
	 */
	default boolean isFeatureIncluded(String tenantId, TenantPlan plan, String featureKey) {
		return resolvePlan(tenantId, plan).includesFeature(featureKey);
	}
}

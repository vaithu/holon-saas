package com.holonplatform.multitenant.permissions.provisioning;

import com.holonplatform.multitenant.TenantPlan;

import java.util.Map;
import java.util.Set;

/**
 * Extension SPI supplying plan-specific default role→permission grants for a newly provisioned
 * tenant.
 *
 * <h2>Why this is an SPI and not read from {@code PlanCatalogue} directly</h2>
 * <p>{@code com.holonplatform.multitenant.plan.PlanCatalogue} (tenant-core) describes
 * <em>entitlements</em> — feature keys, quota values and rate limits — and carries no
 * role→permission data. Permissions are an application-level vocabulary ({@code "VIEW_FINANCIALS"},
 * {@code "customer-details:CREATE"}, ...) that the framework cannot derive from a feature key
 * without inventing policy. So the catalogue is consulted by an adapter the application (or the
 * starter) supplies, and this SPI is the seam the provisioner calls.
 *
 * <h2>Wiring to the plan catalogue</h2>
 * <p>The catalogue is available, so register an adapter bean that maps the plan's effective
 * features (including per-tenant overrides) onto permission grants:
 * <pre>{@code
 * @Bean
 * PlanPermissionDefaultsProvider planPermissionDefaultsProvider(PlanCatalogue catalogue) {
 *     return new PlanPermissionDefaultsProvider() {
 *         @Override
 *         public Map<String, Set<String>> defaultsForTenant(String tenantId, TenantPlan plan) {
 *             Set<String> features = catalogue.resolvePlan(tenantId, plan).features();
 *             Map<String, Set<String>> grants = new LinkedHashMap<>();
 *             if (features.contains(TenantFeature.ADVANCED_REPORTS.key())) {
 *                 grants.put("ANALYST", Set.of("VIEW_REPORTS", "EXPORT_REPORTS"));
 *             }
 *             if (features.contains(TenantFeature.AUDIT_LOG.key())) {
 *                 grants.put("AUDITOR", Set.of("VIEW_AUDIT_LOG"));
 *             }
 *             return grants;
 *         }
 *
 *         @Override
 *         public Map<String, Set<String>> defaultsForPlan(TenantPlan plan) {
 *             return defaultsForTenant(null, plan);
 *         }
 *     };
 * }
 * }</pre>
 *
 * <p>The provisioner adds these grants on top of the baseline seeded by
 * {@code TenantPermissionService#seedDefaultPermissions(String)}; existing grants are preserved
 * because it calls {@code grantPermissions}, which is idempotent.
 */
@FunctionalInterface
public interface PlanPermissionDefaultsProvider {

    /**
     * Returns the extra role→permission grants for {@code plan}. Returning an empty map (or
     * {@code null}) means "no plan-specific defaults" — the baseline seed still runs.
     *
     * @param plan the tenant's subscription plan; never null
     * @return role name → permission strings
     */
    Map<String, Set<String>> defaultsForPlan(TenantPlan plan);

    /**
     * Returns the extra role→permission grants for a specific tenant's effective plan.
     *
     * <p>Overridden by catalogue-backed providers so per-tenant {@code TenantPlanOverride}s are
     * honoured; the default delegates to {@link #defaultsForPlan(TenantPlan)}.
     *
     * @param tenantId the tenant being provisioned; never null
     * @param plan     the tenant's subscription plan; never null
     * @return role name → permission strings
     */
    default Map<String, Set<String>> defaultsForTenant(String tenantId, TenantPlan plan) {
        return defaultsForPlan(plan);
    }
}

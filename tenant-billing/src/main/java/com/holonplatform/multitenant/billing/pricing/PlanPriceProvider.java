package com.holonplatform.multitenant.billing.pricing;

import com.holonplatform.multitenant.TenantPlan;

import java.util.Optional;

/**
 * Supplies billing prices for plans. Billing-owned deliberately: {@code PlanCatalogue} (owned
 * by another module) describes plans and entitlements, not money.
 *
 * <p>Implementations return an empty {@link Optional} when the price is unknown. Callers must
 * refuse to prorate, renew or invoice in that case — a missing price is never treated as zero.
 */
@FunctionalInterface
public interface PlanPriceProvider {

    /**
     * Returns the price of {@code plan} for {@code tenantId}. Tenant-scoped because a provider
     * may negotiate per-tenant pricing.
     *
     * @param tenantId the tenant; must not be null
     * @param plan     the plan; must not be null
     * @return the price, or empty when unknown
     */
    Optional<PlanPrice> priceFor(String tenantId, TenantPlan plan);
}

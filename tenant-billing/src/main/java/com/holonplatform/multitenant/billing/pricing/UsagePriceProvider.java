package com.holonplatform.multitenant.billing.pricing;

import java.util.Optional;

/**
 * Supplies the unit price for a metered usage metric.
 *
 * <p>Returning empty means "price unknown" and must stop invoicing of that metric: charging
 * zero for unpriced usage loses revenue silently, and guessing a price invents money.
 */
@FunctionalInterface
public interface UsagePriceProvider {

    /**
     * @param tenantId the tenant; must not be null
     * @param metric   the metric key; must not be null
     * @return the price, or empty when unknown
     */
    Optional<UsagePrice> priceFor(String tenantId, String metric);
}

package com.holonplatform.multitenant.harness;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;

import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.billing.pricing.PlanPrice;
import com.holonplatform.multitenant.billing.pricing.PlanPriceProvider;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The list prices the console's plan change is prorated with.
 *
 * <p>The billing module deliberately ships no prices: without a {@link PlanPriceProvider} it refuses
 * to prorate rather than billing zero, and the console's plan-change dialog then says it cannot price
 * the change and keeps its confirm button disabled. A harness that offers the action and can never
 * complete it would prove nothing about the flow, so fixed development prices are declared here -
 * the same amounts the seeded invoices were issued at. They are fixture data, not a price list: a
 * deployment supplies its own provider.
 */
@Configuration
public class HarnessPlanPrices {

	@Bean
	public PlanPriceProvider harnessPlanPriceProvider() {
		Map<TenantPlan, String> prices = Map.of(
				TenantPlan.FREE, "0.00",
				TenantPlan.STARTER, "29.00",
				TenantPlan.PROFESSIONAL, "149.00",
				TenantPlan.ENTERPRISE, "499.00");
		return (tenantId, plan) -> Optional.ofNullable(prices.get(plan))
				.map(amount -> new PlanPrice(new BigDecimal(amount), "USD"));
	}
}

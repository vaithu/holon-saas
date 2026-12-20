package com.holonplatform.multitenant.admin.console;

import java.math.BigDecimal;
import java.time.Instant;

import com.holonplatform.multitenant.TenantPlan;

/**
 * What a plan change would cost, computed before anything is written.
 *
 * <p>A downgrade produces a negative {@code netDue}: it is a credit owed to the tenant, which the
 * platform returns rather than inventing a refund. The console shows it as such.
 *
 * @param tenantId           the tenant
 * @param currentPlan        the plan being left
 * @param newPlan            the plan being taken
 * @param subscriptionStatus the subscription status the preview was computed for
 * @param periodStart        start of the current billing period
 * @param periodEnd          end of the current billing period
 * @param effectiveAt        when the change would take effect
 * @param currentPrice       list price of the current plan for a full period
 * @param newPrice           list price of the new plan for a full period
 * @param credit             unused value of the current plan for the rest of the period
 * @param charge             value of the new plan for the rest of the period
 * @param netDue             {@code charge - credit}
 * @param currency           ISO 4217 currency code
 */
public record PlanChangePreview(String tenantId, TenantPlan currentPlan, TenantPlan newPlan,
		String subscriptionStatus, Instant periodStart, Instant periodEnd, Instant effectiveAt,
		BigDecimal currentPrice, BigDecimal newPrice, BigDecimal credit, BigDecimal charge,
		BigDecimal netDue, String currency) {
}

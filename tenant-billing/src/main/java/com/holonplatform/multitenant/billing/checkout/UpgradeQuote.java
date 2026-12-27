package com.holonplatform.multitenant.billing.checkout;

import com.holonplatform.multitenant.TenantPlan;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * What an upgrade to a plan would cost, computed before anything is written.
 *
 * <p>{@code payable} says whether the checkout can sell this change at all: the checkout only
 * sells upgrades, so a change whose net due is zero or negative - a downgrade, or a plan priced
 * no higher than the current one - is quoted but refused, with {@code refusal} saying why and
 * where to do it instead. The money is the platform's own proration; nothing here is estimated.
 *
 * @param tenantId           the tenant
 * @param fromPlan           the plan being left
 * @param toPlan             the plan being taken
 * @param subscriptionStatus the subscription status the quote was computed for
 * @param periodStart        start of the current billing period
 * @param periodEnd          end of the current billing period
 * @param effectiveAt        when the change would take effect
 * @param oldPrice           list price of the current plan for a full period
 * @param newPrice           list price of the new plan for a full period
 * @param credit             unused value of the current plan for the rest of the period
 * @param charge             value of the new plan for the rest of the period
 * @param netDue             {@code charge - credit}
 * @param currency           ISO 4217 currency code
 * @param payable            whether the checkout can raise an invoice for this change
 * @param refusal            why it cannot, or null when it can
 */
public record UpgradeQuote(String tenantId, TenantPlan fromPlan, TenantPlan toPlan, String subscriptionStatus,
        Instant periodStart, Instant periodEnd, Instant effectiveAt, BigDecimal oldPrice, BigDecimal newPrice,
        BigDecimal credit, BigDecimal charge, BigDecimal netDue, String currency, boolean payable, String refusal) {
}

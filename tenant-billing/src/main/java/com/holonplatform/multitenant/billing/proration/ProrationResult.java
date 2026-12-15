package com.holonplatform.multitenant.billing.proration;

import com.holonplatform.multitenant.TenantPlan;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Objects;

/**
 * Result of prorating a mid-cycle plan change.
 *
 * <p>{@code creditAmount} is the unused portion of the old plan for the remainder of the current
 * period; {@code chargeAmount} is the price of the new plan for that same remainder;
 * {@code netDue} is {@code chargeAmount - creditAmount}. A negative {@code netDue} is a credit
 * owed to the tenant: the framework returns it rather than silently inventing a negative invoice
 * or an automatic refund.
 *
 * @param tenantId       tenant
 * @param fromPlan       plan being left
 * @param toPlan         plan being taken
 * @param oldPlanPrice   list price of the old plan for a full period
 * @param newPlanPrice   list price of the new plan for a full period
 * @param creditAmount   unused old-plan value (rounded)
 * @param chargeAmount   new-plan value for the remainder (rounded)
 * @param netDue         {@code chargeAmount - creditAmount} (rounded)
 * @param currency       ISO 4217 code
 * @param periodStart    start of the current billing period
 * @param periodEnd      end of the current billing period
 * @param effectiveAt    clamped effective time of the change
 * @param roundingMode   rounding mode applied to the amounts
 */
public record ProrationResult(String tenantId, TenantPlan fromPlan, TenantPlan toPlan,
        BigDecimal oldPlanPrice, BigDecimal newPlanPrice, BigDecimal creditAmount,
        BigDecimal chargeAmount, BigDecimal netDue, String currency, Instant periodStart,
        Instant periodEnd, Instant effectiveAt, RoundingMode roundingMode) {

    public ProrationResult {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(fromPlan, "fromPlan must not be null");
        Objects.requireNonNull(toPlan, "toPlan must not be null");
        Objects.requireNonNull(oldPlanPrice, "oldPlanPrice must not be null");
        Objects.requireNonNull(newPlanPrice, "newPlanPrice must not be null");
        Objects.requireNonNull(creditAmount, "creditAmount must not be null");
        Objects.requireNonNull(chargeAmount, "chargeAmount must not be null");
        Objects.requireNonNull(netDue, "netDue must not be null");
        Objects.requireNonNull(currency, "currency must not be null");
        Objects.requireNonNull(periodStart, "periodStart must not be null");
        Objects.requireNonNull(periodEnd, "periodEnd must not be null");
        Objects.requireNonNull(effectiveAt, "effectiveAt must not be null");
        Objects.requireNonNull(roundingMode, "roundingMode must not be null");
    }
}

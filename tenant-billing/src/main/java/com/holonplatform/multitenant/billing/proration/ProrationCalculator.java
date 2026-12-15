package com.holonplatform.multitenant.billing.proration;

import com.holonplatform.multitenant.TenantPlan;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;

/**
 * Pure calculator for mid-cycle plan-change proration.
 *
 * <h2>Algorithm</h2>
 * <p>The unused fraction of the current period is
 * {@code (periodEnd - changeAt) / (periodEnd - periodStart)}, computed at 12 decimal places with
 * {@link RoundingMode#HALF_UP} as an intermediate fraction. The old plan's unused value
 * (credit) and the new plan's value for the same remaining time (charge) are each rounded to
 * two decimal places with the caller-supplied rounding mode, and {@code netDue = charge - credit}.
 * Because both sides use the same rounded fraction, the result is deterministic and does not
 * depend on the day count convention of a particular month.
 *
 * <p>A {@code changeAt} before {@code periodStart} is clamped to {@code periodStart} (a full
 * period remains); a {@code changeAt} at or after {@code periodEnd} is rejected — there is no
 * remaining period to prorate, and treating it as zero would hide a mis-sequenced renewal.
 *
 * <p>Amounts are pre-tax; tax is applied by the invoice assembler with its own
 * {@code TaxRule}.
 */
public final class ProrationCalculator {

    /** Scale of the intermediate time fraction. */
    private static final int FRACTION_SCALE = 12;

    /** Scale of monetary outputs. */
    private static final int MONEY_SCALE = 2;

    private ProrationCalculator() {
    }

    /**
     * Computes proration for a plan change.
     *
     * @param tenantId      tenant; must not be null
     * @param fromPlan      old plan; must not be null
     * @param toPlan        new plan; must not be null
     * @param oldPlanPrice  old plan full-period price; must not be null or negative
     * @param newPlanPrice  new plan full-period price; must not be null or negative
     * @param currency      ISO 4217 currency code; must not be null
     * @param periodStart   period start; must not be null
     * @param periodEnd     period end; must not be null and after {@code periodStart}
     * @param changeAt      when the change takes effect; must not be null and before {@code periodEnd}
     * @param roundingMode  explicit rounding mode for monetary amounts; must not be null
     * @return the proration result; never null
     */
    public static ProrationResult calculate(String tenantId, TenantPlan fromPlan, TenantPlan toPlan,
            BigDecimal oldPlanPrice, BigDecimal newPlanPrice, String currency,
            Instant periodStart, Instant periodEnd, Instant changeAt, RoundingMode roundingMode) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(fromPlan, "fromPlan must not be null");
        Objects.requireNonNull(toPlan, "toPlan must not be null");
        Objects.requireNonNull(oldPlanPrice, "oldPlanPrice must not be null");
        Objects.requireNonNull(newPlanPrice, "newPlanPrice must not be null");
        Objects.requireNonNull(currency, "currency must not be null");
        Objects.requireNonNull(periodStart, "periodStart must not be null");
        Objects.requireNonNull(periodEnd, "periodEnd must not be null");
        Objects.requireNonNull(changeAt, "changeAt must not be null");
        Objects.requireNonNull(roundingMode, "roundingMode must not be null");
        if (oldPlanPrice.signum() < 0 || newPlanPrice.signum() < 0) {
            throw new IllegalArgumentException("plan prices must not be negative");
        }
        if (!periodEnd.isAfter(periodStart)) {
            throw new IllegalArgumentException("periodEnd must be after periodStart");
        }
        if (!changeAt.isBefore(periodEnd)) {
            throw new IllegalArgumentException(
                    "changeAt must be before periodEnd; there is no remaining period to prorate");
        }
        Instant effectiveAt = changeAt.isBefore(periodStart) ? periodStart : changeAt;

        long totalMillis = Duration.between(periodStart, periodEnd).toMillis();
        long remainingMillis = Duration.between(effectiveAt, periodEnd).toMillis();
        if (totalMillis <= 0) {
            throw new IllegalArgumentException("billing period must have a positive duration");
        }
        BigDecimal fraction = BigDecimal.valueOf(remainingMillis)
                .divide(BigDecimal.valueOf(totalMillis), FRACTION_SCALE, RoundingMode.HALF_UP);

        BigDecimal credit = oldPlanPrice.multiply(fraction).setScale(MONEY_SCALE, roundingMode);
        BigDecimal charge = newPlanPrice.multiply(fraction).setScale(MONEY_SCALE, roundingMode);
        BigDecimal netDue = charge.subtract(credit).setScale(MONEY_SCALE, roundingMode);

        return new ProrationResult(tenantId, fromPlan, toPlan, oldPlanPrice, newPlanPrice, credit,
                charge, netDue, currency.trim().toUpperCase(Locale.ROOT), periodStart, periodEnd,
                effectiveAt, roundingMode);
    }
}

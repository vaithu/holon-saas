package com.holonplatform.multitenant.billing.proration;

import com.holonplatform.multitenant.TenantPlan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

/**
 * Unit tests for {@link ProrationCalculator}.
 *
 * <p>Proration decides what a tenant is charged when it changes plan mid-period. The calculator
 * is pure, so these tests document the exact algorithm: unused-fraction credit and new-plan
 * charge at the same 12-decimal fraction, both rounded to 2 decimals with the caller's rounding
 * mode, and a negative net due never collapsed to zero.
 */
class ProrationCalculatorTest {

    private static final Instant PERIOD_START = Instant.parse("2025-01-01T00:00:00Z");
    private static final Instant PERIOD_END = PERIOD_START.plus(Duration.ofDays(30));

    @Test
    @DisplayName("half-way through the period: upgrades charge the prorated difference")
    void calculate_halfPeriodUpgrade() {
        Instant changeAt = PERIOD_START.plus(Duration.ofDays(15));

        ProrationResult result = ProrationCalculator.calculate("acme", TenantPlan.STARTER,
                TenantPlan.PROFESSIONAL, new BigDecimal("100.00"), new BigDecimal("200.00"), "usd",
                PERIOD_START, PERIOD_END, changeAt, RoundingMode.HALF_UP);

        assertThat(result.tenantId()).isEqualTo("acme");
        assertThat(result.fromPlan()).isEqualTo(TenantPlan.STARTER);
        assertThat(result.toPlan()).isEqualTo(TenantPlan.PROFESSIONAL);
        assertThat(result.creditAmount()).isEqualByComparingTo("50.00");
        assertThat(result.chargeAmount()).isEqualByComparingTo("100.00");
        assertThat(result.netDue()).isEqualByComparingTo("50.00");
        assertThat(result.currency()).isEqualTo("USD");
        assertThat(result.effectiveAt()).isEqualTo(changeAt);
        assertThat(result.roundingMode()).isEqualTo(RoundingMode.HALF_UP);
    }

    @Test
    @DisplayName("a downgrade yields a negative net due rather than zero")
    void calculate_downgrade_yieldsNegativeNetDue() {
        Instant changeAt = PERIOD_START.plus(Duration.ofDays(15));

        ProrationResult result = ProrationCalculator.calculate("acme", TenantPlan.PROFESSIONAL,
                TenantPlan.STARTER, new BigDecimal("200.00"), new BigDecimal("100.00"), "USD",
                PERIOD_START, PERIOD_END, changeAt, RoundingMode.HALF_UP);

        assertThat(result.creditAmount()).isEqualByComparingTo("100.00");
        assertThat(result.chargeAmount()).isEqualByComparingTo("50.00");
        assertThat(result.netDue()).isEqualByComparingTo("-50.00");
    }

    @Test
    @DisplayName("a change at period start prorates the whole period")
    void calculate_changeAtPeriodStart_proratesWholePeriod() {
        ProrationResult result = ProrationCalculator.calculate("acme", TenantPlan.STARTER,
                TenantPlan.PROFESSIONAL, new BigDecimal("100.00"), new BigDecimal("200.00"), "USD",
                PERIOD_START, PERIOD_END, PERIOD_START, RoundingMode.HALF_UP);

        assertThat(result.creditAmount()).isEqualByComparingTo("100.00");
        assertThat(result.chargeAmount()).isEqualByComparingTo("200.00");
        assertThat(result.netDue()).isEqualByComparingTo("100.00");
    }

    @Test
    @DisplayName("a change before the period start is clamped to the period start")
    void calculate_changeBeforePeriodStart_isClamped() {
        Instant beforeStart = PERIOD_START.minus(Duration.ofDays(5));

        ProrationResult result = ProrationCalculator.calculate("acme", TenantPlan.STARTER,
                TenantPlan.PROFESSIONAL, new BigDecimal("100.00"), new BigDecimal("200.00"), "USD",
                PERIOD_START, PERIOD_END, beforeStart, RoundingMode.HALF_UP);

        assertThat(result.effectiveAt()).isEqualTo(PERIOD_START);
        assertThat(result.creditAmount()).isEqualByComparingTo("100.00");
        assertThat(result.chargeAmount()).isEqualByComparingTo("200.00");
    }

    @Test
    @DisplayName("a change for the same price nets to zero")
    void calculate_samePrice_netsToZero() {
        Instant changeAt = PERIOD_START.plus(Duration.ofDays(10));

        ProrationResult result = ProrationCalculator.calculate("acme", TenantPlan.STARTER,
                TenantPlan.STARTER, new BigDecimal("99.00"), new BigDecimal("99.00"), "USD",
                PERIOD_START, PERIOD_END, changeAt, RoundingMode.HALF_UP);

        assertThat(result.netDue()).isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("the caller's rounding mode decides the second decimal, not a hidden default")
    void calculate_appliesRoundingModeToBothSides() {
        // Two thirds of the period remains: 10.00 * 0.666666666667 = 6.66666666667.
        Instant changeAt = PERIOD_START.plus(Duration.ofDays(1));
        Instant periodEnd = PERIOD_START.plus(Duration.ofDays(3));

        ProrationResult halfUp = ProrationCalculator.calculate("acme", TenantPlan.STARTER,
                TenantPlan.STARTER, new BigDecimal("10.00"), new BigDecimal("10.00"), "USD",
                PERIOD_START, periodEnd, changeAt, RoundingMode.HALF_UP);
        ProrationResult down = ProrationCalculator.calculate("acme", TenantPlan.STARTER,
                TenantPlan.STARTER, new BigDecimal("10.00"), new BigDecimal("10.00"), "USD",
                PERIOD_START, periodEnd, changeAt, RoundingMode.DOWN);

        assertThat(halfUp.creditAmount()).isEqualByComparingTo("6.67");
        assertThat(halfUp.chargeAmount()).isEqualByComparingTo("6.67");
        assertThat(down.creditAmount()).isEqualByComparingTo("6.66");
        assertThat(down.chargeAmount()).isEqualByComparingTo("6.66");
    }

    @Test
    @DisplayName("rejects a change at or after the period end")
    void calculate_rejectsChangeAtOrAfterPeriodEnd() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> ProrationCalculator.calculate("acme", TenantPlan.STARTER,
                        TenantPlan.PROFESSIONAL, new BigDecimal("100.00"), new BigDecimal("200.00"),
                        "USD", PERIOD_START, PERIOD_END, PERIOD_END, RoundingMode.HALF_UP))
                .withMessageContaining("periodEnd");

        assertThatIllegalArgumentException()
                .isThrownBy(() -> ProrationCalculator.calculate("acme", TenantPlan.STARTER,
                        TenantPlan.PROFESSIONAL, new BigDecimal("100.00"), new BigDecimal("200.00"),
                        "USD", PERIOD_START, PERIOD_END, PERIOD_END.plusSeconds(1),
                        RoundingMode.HALF_UP));
    }

    @Test
    @DisplayName("rejects an empty billing period")
    void calculate_rejectsEmptyPeriod() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> ProrationCalculator.calculate("acme", TenantPlan.STARTER,
                        TenantPlan.PROFESSIONAL, new BigDecimal("100.00"), new BigDecimal("200.00"),
                        "USD", PERIOD_START, PERIOD_START, PERIOD_START, RoundingMode.HALF_UP));
    }

    @Test
    @DisplayName("rejects negative prices rather than prorating a credit")
    void calculate_rejectsNegativePrices() {
        Instant changeAt = PERIOD_START.plus(Duration.ofDays(1));

        assertThatIllegalArgumentException()
                .isThrownBy(() -> ProrationCalculator.calculate("acme", TenantPlan.STARTER,
                        TenantPlan.PROFESSIONAL, new BigDecimal("-1.00"), new BigDecimal("200.00"),
                        "USD", PERIOD_START, PERIOD_END, changeAt, RoundingMode.HALF_UP))
                .withMessageContaining("negative");
    }

    @Test
    @DisplayName("fails on null arguments instead of guessing a price or rounding mode")
    void calculate_rejectsNullInputs() {
        Instant changeAt = PERIOD_START.plus(Duration.ofDays(1));

        assertThatNullPointerException().isThrownBy(() -> ProrationCalculator.calculate(null,
                TenantPlan.STARTER, TenantPlan.PROFESSIONAL, new BigDecimal("100.00"),
                new BigDecimal("200.00"), "USD", PERIOD_START, PERIOD_END, changeAt,
                RoundingMode.HALF_UP));
        assertThatNullPointerException().isThrownBy(() -> ProrationCalculator.calculate("acme",
                TenantPlan.STARTER, TenantPlan.PROFESSIONAL, new BigDecimal("100.00"),
                new BigDecimal("200.00"), "USD", PERIOD_START, PERIOD_END, changeAt, null));
    }
}

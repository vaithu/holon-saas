package com.holonplatform.multitenant.billing.tax;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

/**
 * Unit tests for {@link TaxCalculator} and {@link TaxRule}.
 *
 * <p>The calculator is pure, so these tests pin the exact arithmetic: the intermediate scale, the
 * rule's rounding mode, and the guarantee that a missing rule is a caller error rather than
 * "no tax".
 */
class TaxCalculatorTest {

    private final TaxCalculator calculator = new TaxCalculator();

    @Test
    @DisplayName("applies the rate to the net amount and normalises the currency code")
    void calculate_appliesRate_andNormalisesCurrency() {
        TaxRule rule = new TaxRule("GST", new BigDecimal("0.20"), 2, RoundingMode.HALF_UP);

        TaxAmount result = calculator.calculate("usd", new BigDecimal("100.00"), rule);

        assertThat(result.taxableAmount()).isEqualByComparingTo("100.00");
        assertThat(result.taxRate()).isEqualByComparingTo("0.20");
        assertThat(result.taxAmount()).isEqualByComparingTo("20.00");
        assertThat(result.totalAmount()).isEqualByComparingTo("120.00");
        assertThat(result.currency()).isEqualTo("USD");
        assertThat(result.roundingMode()).isEqualTo(RoundingMode.HALF_UP);
    }

    @Test
    @DisplayName("rounds the tax amount with the rule's rounding mode")
    void calculate_roundsWithRuleRoundingMode() {
        // 19.99 * 0.0875 = 1.749125 -> 1.75 under HALF_UP, 1.74 under DOWN.
        BigDecimal net = new BigDecimal("19.99");
        TaxRule halfUp = new TaxRule("VAT", new BigDecimal("0.0875"), 2, RoundingMode.HALF_UP);
        TaxRule down = new TaxRule("VAT", new BigDecimal("0.0875"), 2, RoundingMode.DOWN);

        assertThat(calculator.calculate("EUR", net, halfUp).taxAmount()).isEqualByComparingTo("1.75");
        assertThat(calculator.calculate("EUR", net, down).taxAmount()).isEqualByComparingTo("1.74");
    }

    @Test
    @DisplayName("rounds the taxable amount itself at the rule's scale")
    void calculate_roundsTaxableAmount() {
        TaxRule halfUp = new TaxRule("Tax", BigDecimal.ZERO, 2, RoundingMode.HALF_UP);
        TaxRule down = new TaxRule("Tax", BigDecimal.ZERO, 2, RoundingMode.DOWN);

        assertThat(calculator.calculate("USD", new BigDecimal("10.005"), halfUp).taxableAmount())
                .isEqualByComparingTo("10.01");
        assertThat(calculator.calculate("USD", new BigDecimal("10.005"), down).taxableAmount())
                .isEqualByComparingTo("10.00");
    }

    @Test
    @DisplayName("a zero rate is explicit and produces zero tax")
    void calculate_zeroRate_producesZeroTax() {
        TaxRule rule = new TaxRule("None", BigDecimal.ZERO, 2, RoundingMode.HALF_UP);

        TaxAmount result = calculator.calculate("GBP", new BigDecimal("50.00"), rule);

        assertThat(result.taxAmount()).isEqualByComparingTo("0.00");
        assertThat(result.totalAmount()).isEqualByComparingTo("50.00");
    }

    @Test
    @DisplayName("tax and total always carry the rule's scale")
    void calculate_usesRuleScale() {
        TaxRule rule = new TaxRule("JPY", new BigDecimal("0.10"), 0, RoundingMode.HALF_UP);

        TaxAmount result = calculator.calculate("JPY", new BigDecimal("1000"), rule);

        assertThat(result.taxAmount().scale()).isZero();
        assertThat(result.taxAmount()).isEqualByComparingTo("100");
        assertThat(result.totalAmount()).isEqualByComparingTo("1100");
    }

    @Test
    @DisplayName("rejects a negative taxable amount instead of producing negative tax")
    void calculate_rejectsNegativeAmount() {
        TaxRule rule = new TaxRule("GST", new BigDecimal("0.20"), 2, RoundingMode.HALF_UP);

        assertThatIllegalArgumentException()
                .isThrownBy(() -> calculator.calculate("USD", new BigDecimal("-1.00"), rule))
                .withMessageContaining("negative");
    }

    @Test
    @DisplayName("rejects a blank currency code")
    void calculate_rejectsBlankCurrency() {
        TaxRule rule = new TaxRule("GST", new BigDecimal("0.20"), 2, RoundingMode.HALF_UP);

        assertThatIllegalArgumentException()
                .isThrownBy(() -> calculator.calculate("  ", new BigDecimal("10.00"), rule))
                .withMessageContaining("currency");
    }

    @Test
    @DisplayName("fails on null arguments rather than guessing a rate or currency")
    void calculate_rejectsNullInputs() {
        TaxRule rule = new TaxRule("GST", new BigDecimal("0.20"), 2, RoundingMode.HALF_UP);
        BigDecimal amount = new BigDecimal("10.00");

        assertThatNullPointerException()
                .isThrownBy(() -> calculator.calculate(null, amount, rule));
        assertThatNullPointerException()
                .isThrownBy(() -> calculator.calculate("USD", null, rule));
        assertThatNullPointerException()
                .isThrownBy(() -> calculator.calculate("USD", amount, null));
    }

    @Test
    @DisplayName("TaxRule rejects an unknown rounding mode, a blank name and a bad scale")
    void taxRule_validatesItsContract() {
        assertThatNullPointerException().isThrownBy(
                () -> new TaxRule("GST", new BigDecimal("0.20"), 2, null));
        assertThatIllegalArgumentException().isThrownBy(
                () -> new TaxRule(" ", new BigDecimal("0.20"), 2, RoundingMode.HALF_UP));
        assertThatIllegalArgumentException().isThrownBy(
                () -> new TaxRule("GST", new BigDecimal("-0.01"), 2, RoundingMode.HALF_UP));
        assertThatIllegalArgumentException().isThrownBy(
                () -> new TaxRule("GST", new BigDecimal("0.20"), 7, RoundingMode.HALF_UP));
    }
}

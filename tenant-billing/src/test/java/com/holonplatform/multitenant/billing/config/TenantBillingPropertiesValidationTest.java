package com.holonplatform.multitenant.billing.config;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The configuration rules {@link TenantBillingProperties} enforces at startup, on top of what its
 * setters already reject: values that would silently produce wrong money (a tax rate that is a
 * percentage where a fraction is expected, a negative scale) or a schedule the scheduler would
 * refuse at the first run.
 */
class TenantBillingPropertiesValidationTest {

    @Test
    void theShippedDefaultsAreValid() {
        assertThatCode(() -> new TenantBillingProperties().validate()).doesNotThrowAnyException();
    }

    @Test
    void aTaxRateMustBeAFraction() {
        TenantBillingProperties percentage = new TenantBillingProperties();
        percentage.getTax().setRate(new BigDecimal("20"));
        assertThatThrownBy(percentage::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.billing.tax.rate")
                .hasMessageContaining("fraction");

        TenantBillingProperties negative = new TenantBillingProperties();
        negative.getTax().setRate(new BigDecimal("-0.1"));
        assertThatThrownBy(negative::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.billing.tax.rate");

        TenantBillingProperties fraction = new TenantBillingProperties();
        fraction.getTax().setRate(new BigDecimal("0.20"));
        assertThatCode(fraction::validate).doesNotThrowAnyException();
    }

    @Test
    void aNegativeTaxScaleIsRejected() {
        TenantBillingProperties properties = new TenantBillingProperties();
        properties.getTax().setScale(-1);

        assertThatThrownBy(properties::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.billing.tax.scale");
    }

    @Test
    void aConfiguredWebhookProviderNeedsASignatureHeader() {
        TenantBillingProperties unconfigured = new TenantBillingProperties();
        unconfigured.getWebhook().setSignatureHeader(" ");
        assertThatCode(unconfigured::validate).doesNotThrowAnyException();

        TenantBillingProperties configured = new TenantBillingProperties();
        configured.getWebhook().setProviderId("stripe");
        configured.getWebhook().setSignatureHeader(" ");
        assertThatThrownBy(configured::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.billing.webhook.signature-header");
    }

    @Test
    void aBlankWebhookSecretIsNotAnError() {
        // No secret means every signature check fails closed — the documented behaviour of a
        // deployment that has not finished configuring its provider, not a typo.
        TenantBillingProperties properties = new TenantBillingProperties();
        properties.getWebhook().setProviderId("stripe");
        properties.getWebhook().setSecret("  ");

        assertThatCode(properties::validate).doesNotThrowAnyException();
    }

    @Test
    void anEnabledJobNeedsAUsableSchedule() {
        TenantBillingProperties renewal = new TenantBillingProperties();
        renewal.getRenewal().setIntervalMs(0L);
        assertThatThrownBy(renewal::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.billing.renewal.interval-ms");

        TenantBillingProperties dunning = new TenantBillingProperties();
        dunning.getDunning().setInitialDelayMs(-1L);
        assertThatThrownBy(dunning::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.billing.dunning.initial-delay-ms");

        TenantBillingProperties usage = new TenantBillingProperties();
        usage.getUsage().getReconciliation().setIntervalMs(0L);
        assertThatThrownBy(usage::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.billing.usage.reconciliation.interval-ms");
    }

    @Test
    void aDisabledJobIsNotChecked() {
        TenantBillingProperties properties = new TenantBillingProperties();
        properties.getRenewal().setEnabled(false);
        properties.getRenewal().setIntervalMs(0L);
        properties.getDunning().setEnabled(false);
        properties.getDunning().setIntervalMs(0L);
        properties.getUsage().getReconciliation().setEnabled(false);
        properties.getUsage().getReconciliation().setIntervalMs(0L);

        assertThatCode(properties::validate).doesNotThrowAnyException();
    }

    @Test
    void aNegativeRetryOffsetIsRejected() {
        TenantBillingProperties properties = new TenantBillingProperties();
        properties.getDunning().setRetrySchedule(List.of(Duration.ofDays(1), Duration.ofHours(-2)));

        assertThatThrownBy(properties::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.billing.dunning.retry-schedule");
    }
}
package com.holonplatform.multitenant.security.config;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The configuration rules {@link TenantIdentityProperties} enforces at startup — and the values it
 * deliberately leaves alone: a zero or negative session timeout and a
 * {@code max-concurrent-sessions-per-user <= 0} disable those limits, which is documented.
 */
class TenantIdentityPropertiesValidationTest {

    @Test
    void theShippedDefaultsAreValid() {
        assertThatCode(() -> new TenantIdentityProperties().validate()).doesNotThrowAnyException();
    }

    @Test
    void anEnabledApiKeyFilterNeedsAHeaderName() {
        TenantIdentityProperties enabled = new TenantIdentityProperties();
        enabled.getApiKey().setHeaderName("  ");
        assertThatThrownBy(enabled::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.identity.api-key.header-name");

        TenantIdentityProperties disabled = new TenantIdentityProperties();
        disabled.getApiKey().setEnabled(false);
        disabled.getApiKey().setHeaderName("");
        assertThatCode(disabled::validate).doesNotThrowAnyException();
    }

    @Test
    void sessionLimitsThatMeanDisabledAreAccepted() {
        TenantIdentityProperties properties = new TenantIdentityProperties();
        properties.getSession().setIdleTimeout(Duration.ZERO);
        properties.getSession().setAbsoluteTimeout(Duration.ofSeconds(-1));
        properties.getSession().setMaxConcurrentSessionsPerUser(0);

        assertThatCode(properties::validate).doesNotThrowAnyException();
    }

    @Test
    void aNullSessionDurationIsRejected() {
        TenantIdentityProperties properties = new TenantIdentityProperties();
        properties.getSession().setTouchInterval(null);

        assertThatThrownBy(properties::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.identity.session.touch-interval");
    }

    @Test
    void enabledMfaNeedsAUsableTotpConfiguration() {
        TenantIdentityProperties digits = new TenantIdentityProperties();
        digits.getMfa().setDigits(0);
        assertThatThrownBy(digits::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.identity.mfa.digits");

        TenantIdentityProperties period = new TenantIdentityProperties();
        period.getMfa().setPeriodSeconds(0);
        assertThatThrownBy(period::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.identity.mfa.period-seconds");

        TenantIdentityProperties issuer = new TenantIdentityProperties();
        issuer.getMfa().setIssuer(" ");
        assertThatThrownBy(issuer::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.identity.mfa.issuer");
    }

    @Test
    void negativeDriftAndBackupCodeCountsAreRejected_evenWithMfaOff() {
        TenantIdentityProperties drift = new TenantIdentityProperties();
        drift.getMfa().setEnabled(false);
        drift.getMfa().setAllowedDriftSteps(-1);
        assertThatThrownBy(drift::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.identity.mfa.allowed-drift-steps");

        TenantIdentityProperties backupCodes = new TenantIdentityProperties();
        backupCodes.getMfa().setEnabled(false);
        backupCodes.getMfa().setBackupCodeCount(-1);
        assertThatThrownBy(backupCodes::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.identity.mfa.backup-code-count");
    }
}
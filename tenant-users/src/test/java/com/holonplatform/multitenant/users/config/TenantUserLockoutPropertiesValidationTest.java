package com.holonplatform.multitenant.users.config;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The configuration rules {@link TenantUserLockoutProperties} enforces at startup. There is no
 * "disabled" value: an attempt count of zero or less and a zero lockout duration both mean the
 * lockout silently protects nothing.
 */
class TenantUserLockoutPropertiesValidationTest {

    @Test
    void theShippedDefaultsAreValid() {
        assertThatCode(() -> new TenantUserLockoutProperties().validate()).doesNotThrowAnyException();
    }

    @Test
    void anAttemptCountBelowOneIsRejected() {
        TenantUserLockoutProperties properties = new TenantUserLockoutProperties();
        properties.setMaxAttempts(0);

        assertThatThrownBy(properties::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.users.lockout.max-attempts");
    }

    @Test
    void aNonPositiveLockoutDurationIsRejected() {
        TenantUserLockoutProperties zero = new TenantUserLockoutProperties();
        zero.setDuration(Duration.ZERO);
        assertThatThrownBy(zero::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.users.lockout.duration");

        TenantUserLockoutProperties negative = new TenantUserLockoutProperties();
        negative.setDuration(Duration.ofMinutes(-1));
        assertThatThrownBy(negative::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.users.lockout.duration");
    }
}
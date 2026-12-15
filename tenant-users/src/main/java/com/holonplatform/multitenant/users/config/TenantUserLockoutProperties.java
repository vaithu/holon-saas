package com.holonplatform.multitenant.users.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Login-lockout configuration for tenant users.
 *
 * <pre>
 * holon.tenant.users.lockout.max-attempts=5
 * holon.tenant.users.lockout.duration=15m
 * </pre>
 */
@ConfigurationProperties(prefix = "holon.tenant.users.lockout")
public class TenantUserLockoutProperties {

    /** Consecutive failed login attempts that trigger a lockout. Default: {@code 5}. */
    private int maxAttempts = 5;

    /** How long an account stays locked after too many failed logins. Default: 15 minutes. */
    private Duration duration = Duration.ofMinutes(15);

    public int getMaxAttempts() {
        return maxAttempts;
    }

    public void setMaxAttempts(int maxAttempts) {
        this.maxAttempts = maxAttempts;
    }

    public Duration getDuration() {
        return duration;
    }

    public void setDuration(Duration duration) {
        this.duration = duration;
    }
}

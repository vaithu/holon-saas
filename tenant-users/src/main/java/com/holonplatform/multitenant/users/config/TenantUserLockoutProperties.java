package com.holonplatform.multitenant.users.config;

import com.holonplatform.multitenant.config.ConfigurationChecks;
import org.springframework.beans.factory.InitializingBean;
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
public class TenantUserLockoutProperties implements InitializingBean {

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

    /**
     * Fails startup when a bound value cannot work.
     *
     * <p>There is no "disabled" value here: {@code max-attempts <= 0} locks an account on its first
     * failed login (or never, depending on the comparison), and a zero or negative {@code duration}
     * releases the lock immediately, so the lockout silently protects nothing. An application that
     * does not want lockout does not wire the listener.
     */
    public void validate() {
        ConfigurationChecks.requirePositive(maxAttempts, "holon.tenant.users.lockout.max-attempts");
        ConfigurationChecks.requirePositive(duration, "holon.tenant.users.lockout.duration");
    }

    @Override
    public void afterPropertiesSet() {
        validate();
    }
}

package com.holonplatform.multitenant.security.config;

import com.holonplatform.multitenant.security.mfa.Totp;
import com.holonplatform.multitenant.security.session.TenantSessionFixationPolicy;
import com.holonplatform.multitenant.security.session.TenantSessionPolicy;
import com.holonplatform.multitenant.config.ConfigurationChecks;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Configuration properties for the identity-platform security features (API keys, sessions, MFA
 * and per-tenant identity providers), all prefixed with {@code holon.tenant.identity}.
 *
 * <pre>{@code
 * holon:
 *   tenant:
 *     identity:
 *       api-key:
 *         enabled: true                 # register the API key authentication filter
 *         header-name: X-API-Key
 *         filter-order: -80
 *         store: auto                   # auto | memory | datastore
 *       session:
 *         enabled: true                 # register the session validation filter
 *         idle-timeout: 30m             # zero/negative disables
 *         absolute-timeout: 12h         # zero/negative disables
 *         max-concurrent-sessions-per-user: 5   # <= 0 disables
 *         fixation-policy: CHANGE_SESSION_ID    # CHANGE_SESSION_ID | INVALIDATE_SESSION | NONE
 *         touch-interval: 60s
 *         filter-order: -70
 *         store: auto
 *       mfa:
 *         enabled: true
 *         digits: 6
 *         period-seconds: 30
 *         allowed-drift-steps: 1
 *         issuer: Holon SaaS
 *         backup-code-count: 10
 *         step-up-validity: 5m
 *         store: auto
 *       identity-provider:
 *         store: auto
 * }</pre>
 */
@ConfigurationProperties(prefix = "holon.tenant.identity")
public class TenantIdentityProperties implements InitializingBean {

    private final ApiKey apiKey = new ApiKey();
    private final Session session = new Session();
    private final Mfa mfa = new Mfa();
    private final IdentityProvider identityProvider = new IdentityProvider();

    /**
     * Fails startup when a bound value cannot work.
     *
     * <p>The values that mean "disabled" are left alone on purpose: a zero or negative session
     * timeout and a {@code max-concurrent-sessions-per-user <= 0} disable those limits, which is
     * documented. What is checked is what cannot mean anything — a blank API-key header name (no
     * request could ever carry a key), a TOTP code length or period of zero or less, a negative
     * drift or backup-code count, a blank issuer, and a null duration where the code dereferences it.
     */
    public void validate() {
        if (apiKey.isEnabled()) {
            ConfigurationChecks.requireNotBlank(apiKey.getHeaderName(), "holon.tenant.identity.api-key.header-name");
        }
        ConfigurationChecks.requireNotNull(session.getIdleTimeout(), "holon.tenant.identity.session.idle-timeout");
        ConfigurationChecks.requireNotNull(session.getAbsoluteTimeout(), "holon.tenant.identity.session.absolute-timeout");
        ConfigurationChecks.requireNotNull(session.getTouchInterval(), "holon.tenant.identity.session.touch-interval");
        ConfigurationChecks.requireNotNull(session.getFixationPolicy(), "holon.tenant.identity.session.fixation-policy");
        if (mfa.isEnabled()) {
            ConfigurationChecks.requirePositive(mfa.getDigits(), "holon.tenant.identity.mfa.digits");
            ConfigurationChecks.requirePositive(mfa.getPeriodSeconds(), "holon.tenant.identity.mfa.period-seconds");
            ConfigurationChecks.requireNotBlank(mfa.getIssuer(), "holon.tenant.identity.mfa.issuer");
            ConfigurationChecks.requireNotNull(mfa.getStepUpValidity(), "holon.tenant.identity.mfa.step-up-validity");
        }
        ConfigurationChecks.requireNotNegative(mfa.getAllowedDriftSteps(), "holon.tenant.identity.mfa.allowed-drift-steps");
        ConfigurationChecks.requireNotNegative(mfa.getBackupCodeCount(), "holon.tenant.identity.mfa.backup-code-count");
    }

    @Override
    public void afterPropertiesSet() {
        validate();
    }

    public ApiKey getApiKey() { return apiKey; }
    public Session getSession() { return session; }
    public Mfa getMfa() { return mfa; }
    public IdentityProvider getIdentityProvider() { return identityProvider; }

    public static class ApiKey {

        private boolean enabled = true;
        private String headerName = "X-API-Key";
        private int filterOrder = -80;
        private IdentityStoreMode store = IdentityStoreMode.AUTO;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public String getHeaderName() { return headerName; }
        public void setHeaderName(String headerName) { this.headerName = headerName; }

        public int getFilterOrder() { return filterOrder; }
        public void setFilterOrder(int filterOrder) { this.filterOrder = filterOrder; }

        public IdentityStoreMode getStore() { return store; }
        public void setStore(IdentityStoreMode store) {
            this.store = store != null ? store : IdentityStoreMode.AUTO;
        }
    }

    public static class Session {

        private boolean enabled = true;
        private Duration idleTimeout = TenantSessionPolicy.DEFAULT_IDLE_TIMEOUT;
        private Duration absoluteTimeout = TenantSessionPolicy.DEFAULT_ABSOLUTE_TIMEOUT;
        private int maxConcurrentSessionsPerUser =
                TenantSessionPolicy.DEFAULT_MAX_CONCURRENT_SESSIONS_PER_USER;
        private TenantSessionFixationPolicy fixationPolicy = TenantSessionFixationPolicy.CHANGE_SESSION_ID;
        private Duration touchInterval = Duration.ofSeconds(60);
        private int filterOrder = -70;
        private IdentityStoreMode store = IdentityStoreMode.AUTO;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public Duration getIdleTimeout() { return idleTimeout; }
        public void setIdleTimeout(Duration idleTimeout) { this.idleTimeout = idleTimeout; }

        public Duration getAbsoluteTimeout() { return absoluteTimeout; }
        public void setAbsoluteTimeout(Duration absoluteTimeout) { this.absoluteTimeout = absoluteTimeout; }

        public int getMaxConcurrentSessionsPerUser() { return maxConcurrentSessionsPerUser; }
        public void setMaxConcurrentSessionsPerUser(int max) { this.maxConcurrentSessionsPerUser = max; }

        public TenantSessionFixationPolicy getFixationPolicy() { return fixationPolicy; }
        public void setFixationPolicy(TenantSessionFixationPolicy fixationPolicy) {
            this.fixationPolicy = fixationPolicy != null
                    ? fixationPolicy : TenantSessionFixationPolicy.CHANGE_SESSION_ID;
        }

        public Duration getTouchInterval() { return touchInterval; }
        public void setTouchInterval(Duration touchInterval) { this.touchInterval = touchInterval; }

        public int getFilterOrder() { return filterOrder; }
        public void setFilterOrder(int filterOrder) { this.filterOrder = filterOrder; }

        public IdentityStoreMode getStore() { return store; }
        public void setStore(IdentityStoreMode store) {
            this.store = store != null ? store : IdentityStoreMode.AUTO;
        }
    }

    public static class Mfa {

        private boolean enabled = true;
        private int digits = Totp.DEFAULT_DIGITS;
        private int periodSeconds = Totp.DEFAULT_PERIOD_SECONDS;
        private int allowedDriftSteps = Totp.DEFAULT_ALLOWED_DRIFT_STEPS;
        private String issuer = "Holon SaaS";
        private int backupCodeCount = 10;
        private Duration stepUpValidity = Duration.ofMinutes(5);
        private IdentityStoreMode store = IdentityStoreMode.AUTO;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }

        public int getDigits() { return digits; }
        public void setDigits(int digits) { this.digits = digits; }

        public int getPeriodSeconds() { return periodSeconds; }
        public void setPeriodSeconds(int periodSeconds) { this.periodSeconds = periodSeconds; }

        public int getAllowedDriftSteps() { return allowedDriftSteps; }
        public void setAllowedDriftSteps(int allowedDriftSteps) { this.allowedDriftSteps = allowedDriftSteps; }

        public String getIssuer() { return issuer; }
        public void setIssuer(String issuer) { this.issuer = issuer; }

        public int getBackupCodeCount() { return backupCodeCount; }
        public void setBackupCodeCount(int backupCodeCount) { this.backupCodeCount = backupCodeCount; }

        public Duration getStepUpValidity() { return stepUpValidity; }
        public void setStepUpValidity(Duration stepUpValidity) { this.stepUpValidity = stepUpValidity; }

        public IdentityStoreMode getStore() { return store; }
        public void setStore(IdentityStoreMode store) {
            this.store = store != null ? store : IdentityStoreMode.AUTO;
        }
    }

    public static class IdentityProvider {

        private IdentityStoreMode store = IdentityStoreMode.AUTO;

        public IdentityStoreMode getStore() { return store; }
        public void setStore(IdentityStoreMode store) {
            this.store = store != null ? store : IdentityStoreMode.AUTO;
        }
    }
}

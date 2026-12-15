package com.holonplatform.multitenant.quotas.exception;

/**
 * Thrown when a quota check cannot be answered because the quota is misconfigured — an
 * unregistered quota key, a plan with no configured limit, or no tenant bound to the current
 * context — and the active {@link com.holonplatform.multitenant.quotas.QuotaEnforcementPolicy}
 * is configured to fail closed.
 *
 * <p>Before this existed, each of those cases silently returned "unlimited", so a typo in an
 * {@code @EnforceQuota} key disabled enforcement entirely without a single warning.
 */
public class QuotaConfigurationException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String quotaKey;

    public QuotaConfigurationException(String quotaKey, String message) {
        super(message);
        this.quotaKey = quotaKey;
    }

    public QuotaConfigurationException(String quotaKey, String message, Throwable cause) {
        super(message, cause);
        this.quotaKey = quotaKey;
    }

    /** The quota key the check was made for, or {@code null} when it could not be determined. */
    public String getQuotaKey() {
        return quotaKey;
    }
}

package com.holonplatform.multitenant.security.mfa;

import com.holonplatform.multitenant.security.TenantSecurityException;

/**
 * Thrown by {@link MfaStepUpService#requireStepUp(String, String, String)} when the user has not
 * completed a fresh MFA challenge for the requested purpose.
 */
public class MfaStepUpRequiredException extends TenantSecurityException {

    private static final long serialVersionUID = 1L;

    private final String userId;
    private final String purpose;

    public MfaStepUpRequiredException(String userId, String purpose) {
        super("MFA step-up verification is required for user '" + userId + "' to perform '" + purpose + "'");
        this.userId = userId;
        this.purpose = purpose;
    }

    public String getUserId() { return userId; }

    public String getPurpose() { return purpose; }
}

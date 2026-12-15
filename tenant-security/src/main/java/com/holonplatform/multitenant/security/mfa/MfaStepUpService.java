package com.holonplatform.multitenant.security.mfa;

/**
 * Step-up authentication API: a service about to perform a sensitive operation calls
 * {@link #requireStepUp(String, String, String)}; if the user has not recently completed an MFA
 * challenge for that purpose, {@link MfaStepUpRequiredException} is thrown and the UI/API asks
 * for a code, which is submitted to {@link #completeStepUp(String, String, String, String)}.
 *
 * <p>Grants are scoped by tenant, user and purpose, and expire after the configured validity
 * window (default 5 minutes).
 */
public interface MfaStepUpService {

    /** Returns {@code true} if a non-expired step-up grant exists for this user and purpose. */
    boolean isStepUpValid(String tenantId, String userId, String purpose);

    /**
     * Throws {@link MfaStepUpRequiredException} unless a valid grant exists.
     */
    void requireStepUp(String tenantId, String userId, String purpose);

    /**
     * Verifies a TOTP or backup code and records a step-up grant on success.
     *
     * @return {@code true} when verification succeeded and the grant was recorded
     */
    boolean completeStepUp(String tenantId, String userId, String purpose, String code);

    /** Clears one purpose's grant. */
    void clearStepUp(String tenantId, String userId, String purpose);

    /** Clears all step-up grants for a user (call on logout, password/role change, suspension). */
    void clearForUser(String tenantId, String userId);
}

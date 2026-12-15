package com.holonplatform.multitenant.security.mfa;

/**
 * TOTP multi-factor authentication lifecycle and verification for tenant users.
 *
 * <h2>Flow</h2>
 * <ol>
 *   <li>{@link #enroll(String, String, String)} creates a pending enrolment (secret + otpauth
 *       URI + one-time backup codes). The enrolment is not active until
 *       {@link #confirmEnrollment(String, String, String)} succeeds with a valid TOTP code.</li>
 *   <li>{@link #verifyCode(String, String, String)} verifies a TOTP code for an active enrolment;
 *       {@link #verifyBackupCode(String, String, String)} consumes a single-use backup code.</li>
 * </ol>
 *
 * <h2>Enforcement</h2>
 * <p>Tenants have an {@link MfaRequirement} flag; {@link #isMfaRequired(String)} is the check a
 * login flow or sensitive operation should use. The flag is advisory to the framework — this
 * module does not silently intercept the application's login form.
 */
public interface TenantMfaService {

    /** Starts (or restarts) enrolment; returns the secret, URI and plaintext backup codes once. */
    MfaEnrollmentResult enroll(String tenantId, String userId, String accountName);

    /** Confirms a pending enrolment with a valid code, making MFA active for the user. */
    boolean confirmEnrollment(String tenantId, String userId, String code);

    /** Verifies a TOTP code against an active enrolment. */
    boolean verifyCode(String tenantId, String userId, String code);

    /** Verifies and consumes a one-time backup code against an active enrolment. */
    boolean verifyBackupCode(String tenantId, String userId, String code);

    /** Returns {@code true} when the user has a confirmed, enabled enrolment. */
    boolean isMfaEnabled(String tenantId, String userId);

    /** Disables MFA for a user and deletes the enrolment and backup codes. */
    boolean disable(String tenantId, String userId);

    /** Returns the tenant's MFA requirement (never null). */
    MfaRequirement getRequirement(String tenantId);

    /** Sets the tenant's MFA requirement. */
    void setRequirement(String tenantId, MfaRequirement requirement);

    /** Convenience: {@code true} when the tenant's requirement is {@link MfaRequirement#REQUIRED}. */
    boolean isMfaRequired(String tenantId);
}

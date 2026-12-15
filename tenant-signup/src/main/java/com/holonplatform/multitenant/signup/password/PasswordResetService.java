package com.holonplatform.multitenant.signup.password;

/**
 * Password reset and password change service backed by the application-owned
 * {@link com.holonplatform.multitenant.signup.AccountCredentialsStore}.
 *
 * <h2>Security contract</h2>
 * <ul>
 *   <li><strong>Account enumeration:</strong> {@link #requestReset(String, String)} returns the
 *       same observable result (a fresh raw token, no exception) whether or not an account exists
 *       for the email. Tokens are only persisted and only handed to a
 *       {@link PasswordResetSender} when the account exists, so a request for an unknown email
 *       leaves no usable token behind and {@link #confirmReset} fails closed.</li>
 *   <li><strong>Token hygiene:</strong> only the SHA-256 hex digest of the raw token is stored
 *       (see {@link PasswordResetToken}). The raw token is returned once to the caller and passed
 *       to the sender; it is never logged or persisted.</li>
 *   <li><strong>Single outstanding token:</strong> issuing a token invalidates all previous
 *       outstanding tokens for the same tenant+email; confirming one marks it used and
 *       invalidates siblings.</li>
 *   <li><strong>Fail closed:</strong> unknown, expired, used or invalidated tokens — and tokens
 *       presented under a different tenant id — are all rejected with a generic
 *       {@link PasswordResetException}.</li>
 *   <li><strong>Rate limiting:</strong> this service deliberately does not rate-limit reset
 *       requests; callers should apply throttling at the HTTP layer if required.</li>
 * </ul>
 *
 * <p>Credential-store access is performed in platform scope via
 * {@code TenantContext.callInPlatformScope(...)}, because the credentials table is
 * application-owned platform data while the reset tokens live in the tenant schema.
 */
public interface PasswordResetService {

    /**
     * Requests a password reset for the given account.
     *
     * <p>Always returns a freshly generated raw token so callers cannot distinguish existing from
     * non-existent accounts. When the account exists, all older outstanding tokens for the same
     * tenant+email are invalidated, a new token row (SHA-256 hash only) is persisted and — if a
     * {@link PasswordResetSender} bean is available — the raw token is handed to it.
     *
     * <p><strong>Never log the returned token.</strong>
     *
     * @param tenantId tenant (workspace) identifier; must not be null
     * @param email    account email; must not be null
     * @return the raw reset token, returned exactly once
     */
    String requestReset(String tenantId, String email);

    /**
     * Completes a password reset using a token issued by
     * {@link #requestReset(String, String)}.
     */
    void confirmReset(String tenantId, String rawToken, String newRawPassword);

    /**
     * Changes the password of an authenticated account after verifying the current password.
     */
    void changePassword(String tenantId, String email, String currentRawPassword, String newRawPassword);
}

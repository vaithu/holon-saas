package com.holonplatform.multitenant.users;

/**
 * Email-verification service for tenant members.
 *
 * <h2>Token hygiene and fail-closed rules</h2>
 * <ul>
 *   <li>Only the SHA-256 hex digest of the raw token is stored (see
 *       {@link EmailVerificationToken}). The raw token is returned once to the caller and passed
 *       to an {@link EmailVerificationSender} bean when one exists; it is never logged.</li>
 *   <li>Issuing a new token invalidates older outstanding tokens for the same tenant+email;
 *       confirming one marks it used and invalidates siblings.</li>
 *   <li>Unknown, expired, used, invalidated or cross-tenant tokens are rejected with a generic
 *       {@link EmailVerificationException}.</li>
 *   <li>{@link #requestVerification(String, String)} returns a fresh raw token regardless of
 *       whether the account exists or is already verified, so callers cannot enumerate accounts;
 *       tokens are only persisted and only handed to the sender when verification is actually
 *       required.</li>
 * </ul>
 */
public interface EmailVerificationService {

    /**
     * Requests an email-verification token for the given account.
     *
     * <p><strong>Never log the returned token.</strong>
     *
     * @param tenantId tenant (workspace) identifier; must not be null
     * @param email    account email; must not be null
     * @return the raw verification token, returned exactly once
     */
    String requestVerification(String tenantId, String email);

    /**
     * Redeems a verification token and marks the account's email address as verified.
     *
     * @param tenantId tenant (workspace) identifier; must not be null
     * @param rawToken the raw token from the verification link; must not be null
     * @throws EmailVerificationException if the token is unknown, expired, used, invalidated or
     *                                    belongs to another tenant
     */
    void confirmVerification(String tenantId, String rawToken);
}

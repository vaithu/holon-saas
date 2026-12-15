package com.holonplatform.multitenant.signup.password;

/**
 * SPI for delivering password-reset tokens to the account owner (typically an email).
 *
 * <p>Declare a Spring bean implementing this interface to connect the reset flow to your mail
 * provider. When no bean exists, {@link PasswordResetService#requestReset(String, String)} still
 * creates the token and returns it to the caller (useful for tests or in-app delivery), but no
 * message is sent.
 *
 * <p>The {@code rawToken} is supplied exactly once per request and is never persisted or logged by
 * the framework — implementations must not log or store it in plain text either.
 */
@FunctionalInterface
public interface PasswordResetSender {

    /**
     * Delivers a freshly issued password-reset token for the given account.
     *
     * @param tenantId tenant (workspace) identifier
     * @param email    normalized account email
     * @param rawToken the raw (single-use) reset token; embed it in the reset link
     */
    void send(String tenantId, String email, String rawToken);
}

package com.holonplatform.multitenant.users;

/**
 * SPI for delivering email-verification tokens to the account owner.
 *
 * <p>Declare a Spring bean implementing this interface to send verification emails. When no bean
 * exists, {@link EmailVerificationService#requestVerification(String, String)} still creates the
 * token and returns it to the caller, but no message is sent.
 *
 * <p>The {@code rawToken} is supplied exactly once per request and is never persisted or logged by
 * the framework — implementations must not log or store it in plain text either.
 */
@FunctionalInterface
public interface EmailVerificationSender {

    /**
     * Delivers a freshly issued email-verification token.
     *
     * @param tenantId tenant (workspace) identifier
     * @param email    normalized account email
     * @param rawToken the raw (single-use) verification token; embed it in the verify link
     */
    void send(String tenantId, String email, String rawToken);
}

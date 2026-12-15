package com.holonplatform.multitenant.users;

/**
 * Thrown when an email-verification token cannot be redeemed.
 *
 * <p>Messages are deliberately generic so callers cannot distinguish an unknown token from an
 * expired or already-used one.
 */
public class EmailVerificationException extends RuntimeException {

    public EmailVerificationException(String message) {
        super(message);
    }

    public EmailVerificationException(String message, Throwable cause) {
        super(message, cause);
    }
}

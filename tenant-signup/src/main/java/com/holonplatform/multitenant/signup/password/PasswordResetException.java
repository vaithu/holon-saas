package com.holonplatform.multitenant.signup.password;

/**
 * Thrown when a password reset or password change operation cannot be completed.
 *
 * <p>For token-based operations the message is deliberately generic: callers must not be able to
 * distinguish an unknown token from an expired or already-used one, and must never learn whether
 * a reset token was issued for a particular email.
 */
public class PasswordResetException extends RuntimeException {

    public PasswordResetException(String message) {
        super(message);
    }

    public PasswordResetException(String message, Throwable cause) {
        super(message, cause);
    }
}

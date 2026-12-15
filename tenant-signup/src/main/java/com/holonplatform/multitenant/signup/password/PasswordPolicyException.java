package com.holonplatform.multitenant.signup.password;

/**
 * Thrown when a password does not satisfy {@link PasswordPolicy}.
 *
 * <p>The message is the policy's user-facing violation message (see
 * {@link PasswordPolicy#MESSAGE_TOO_SHORT}, {@link PasswordPolicy#MESSAGE_TOO_LONG},
 * {@link PasswordPolicy#MESSAGE_COMPOSITION}).
 */
public class PasswordPolicyException extends RuntimeException {

    public PasswordPolicyException(String message) {
        super(message);
    }
}

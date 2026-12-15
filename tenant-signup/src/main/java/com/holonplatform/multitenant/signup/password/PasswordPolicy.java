package com.holonplatform.multitenant.signup.password;

import java.util.Optional;

/**
 * The single password-strength policy for the whole framework.
 *
 * <p>Rules:
 * <ul>
 *   <li>length between {@value #MIN_LENGTH} and {@value #MAX_LENGTH} characters (the upper bound
 *       guards against hashing multi-megabyte inputs)</li>
 *   <li>at least one letter and at least one digit or symbol (whitespace does not count as a symbol)</li>
 * </ul>
 *
 * <p>Every module that needs to validate a password (sign-up, password reset, password change, ...)
 * must call this class instead of rolling its own validator, so the rules and error messages stay
 * consistent across the framework. The messages are part of the observable behaviour and are
 * asserted verbatim by existing tests — change them only deliberately.
 */
public final class PasswordPolicy {

    /** Minimum accepted password length. */
    public static final int MIN_LENGTH = 8;

    /** Maximum accepted password length. */
    public static final int MAX_LENGTH = 128;

    /** Error message for a password shorter than {@link #MIN_LENGTH}. */
    public static final String MESSAGE_TOO_SHORT =
            "Password must be at least " + MIN_LENGTH + " characters long";

    /** Error message for a password longer than {@link #MAX_LENGTH}. */
    public static final String MESSAGE_TOO_LONG =
            "Password must be at most " + MAX_LENGTH + " characters long";

    /** Error message for a password missing a letter or a digit/symbol. */
    public static final String MESSAGE_COMPOSITION =
            "Password must contain at least one letter and one digit or symbol";

    private PasswordPolicy() {
    }

    /**
     * Validates a raw (plain-text) password against the policy.
     *
     * @param rawPassword the candidate password; null is treated as a policy violation
     * @return an empty {@link Optional} when the password is acceptable, otherwise the
     *         user-facing violation message
     */
    public static Optional<String> validate(String rawPassword) {
        if (rawPassword == null || rawPassword.length() < MIN_LENGTH) {
            return Optional.of(MESSAGE_TOO_SHORT);
        }
        if (rawPassword.length() > MAX_LENGTH) {
            return Optional.of(MESSAGE_TOO_LONG);
        }
        boolean hasLetter = false;
        boolean hasDigitOrSymbol = false;
        for (int i = 0; i < rawPassword.length(); i++) {
            char c = rawPassword.charAt(i);
            if (Character.isLetter(c)) {
                hasLetter = true;
            } else if (Character.isDigit(c)
                    || (!Character.isWhitespace(c) && !Character.isLetterOrDigit(c))) {
                hasDigitOrSymbol = true;
            }
        }
        if (!hasLetter || !hasDigitOrSymbol) {
            return Optional.of(MESSAGE_COMPOSITION);
        }
        return Optional.empty();
    }

    /**
     * Returns {@code true} if the given raw password satisfies the policy.
     */
    public static boolean isValid(String rawPassword) {
        return validate(rawPassword).isEmpty();
    }

    /**
     * Enforces the policy, throwing {@link PasswordPolicyException} carrying the violation message
     * when the password is not acceptable.
     *
     * @param rawPassword the candidate password
     * @throws PasswordPolicyException if the password violates the policy
     */
    public static void enforce(String rawPassword) {
        validate(rawPassword).ifPresent(message -> {
            throw new PasswordPolicyException(message);
        });
    }
}

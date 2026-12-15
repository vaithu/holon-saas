package com.holonplatform.multitenant.signup.password;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PasswordPolicyTest {

    @Test
    @DisplayName("accepts a password with letters and digits at the minimum length")
    void acceptsMinimumLength() {
        assertThat(PasswordPolicy.validate("abcd1234")).isEmpty();
        assertThat(PasswordPolicy.isValid("abcd1234")).isTrue();
    }

    @Test
    @DisplayName("accepts a password with letters and symbols")
    void acceptsLetterAndSymbol() {
        assertThat(PasswordPolicy.validate("abcdefg!")).isEmpty();
    }

    @Test
    @DisplayName("accepts a password at the maximum length")
    void acceptsMaximumLength() {
        String password = "a1" + "x".repeat(PasswordPolicy.MAX_LENGTH - 2);
        assertThat(password).hasSize(PasswordPolicy.MAX_LENGTH);
        assertThat(PasswordPolicy.validate(password)).isEmpty();
    }

    @Test
    @DisplayName("rejects a password shorter than 8 characters with the exact message")
    void rejectsTooShort() {
        assertThat(PasswordPolicy.validate("abc12!")).contains(PasswordPolicy.MESSAGE_TOO_SHORT);
        assertThat(PasswordPolicy.MESSAGE_TOO_SHORT).isEqualTo("Password must be at least 8 characters long");
    }

    @Test
    @DisplayName("rejects a password longer than 128 characters with the exact message")
    void rejectsTooLong() {
        String password = "a1" + "x".repeat(PasswordPolicy.MAX_LENGTH - 1);
        assertThat(password).hasSize(PasswordPolicy.MAX_LENGTH + 1);
        assertThat(PasswordPolicy.validate(password)).contains(PasswordPolicy.MESSAGE_TOO_LONG);
        assertThat(PasswordPolicy.MESSAGE_TOO_LONG).isEqualTo("Password must be at most 128 characters long");
    }

    @Test
    @DisplayName("rejects a password without a digit or symbol with the exact message")
    void rejectsMissingDigitOrSymbol() {
        assertThat(PasswordPolicy.validate("onlyletters")).contains(PasswordPolicy.MESSAGE_COMPOSITION);
        assertThat(PasswordPolicy.validate("12345678")).contains(PasswordPolicy.MESSAGE_COMPOSITION);
        assertThat(PasswordPolicy.validate("letters 1")).isEmpty();
        assertThat(PasswordPolicy.validate("letters ")).contains(PasswordPolicy.MESSAGE_COMPOSITION);
        assertThat(PasswordPolicy.MESSAGE_COMPOSITION)
                .isEqualTo("Password must contain at least one letter and one digit or symbol");
    }

    @Test
    @DisplayName("treats null as a policy violation")
    void rejectsNull() {
        assertThat(PasswordPolicy.validate(null)).contains(PasswordPolicy.MESSAGE_TOO_SHORT);
    }

    @Test
    @DisplayName("enforce throws PasswordPolicyException with the violation message")
    void enforceThrows() {
        assertThatThrownBy(() -> PasswordPolicy.enforce("short"))
                .isInstanceOf(PasswordPolicyException.class)
                .hasMessage(PasswordPolicy.MESSAGE_TOO_SHORT);
        assertThatCode(() -> PasswordPolicy.enforce("abcd1234")).doesNotThrowAnyException();
    }
}

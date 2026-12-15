package com.holonplatform.multitenant.signup;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AccountCredentialsStoreTest {

    private static AccountCredentialsStore minimalStore() {
        return new AccountCredentialsStore() {
            @Override
            public boolean existsByEmail(String tenantId, String email) {
                return false;
            }

            @Override
            public void save(String tenantId, String email, String encodedPassword) {
            }
        };
    }

    @Test
    @DisplayName("findEncodedPassword defaults to empty (fail closed)")
    void findEncodedPassword_defaultsToEmpty() {
        assertThat(minimalStore().findEncodedPassword("acme", "user@acme.test")).isEqualTo(Optional.empty());
    }

    @Test
    @DisplayName("updatePassword default fails loudly instead of silently succeeding")
    void updatePassword_defaultThrowsWithOverrideHint() {
        assertThatThrownBy(() -> minimalStore().updatePassword("acme", "user@acme.test", "encoded"))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("override");
    }

    @Test
    @DisplayName("create default still works for existing implementations")
    void create_defaultFallsBackToExistsAndSave() {
        boolean[] saved = { false };
        AccountCredentialsStore store = new AccountCredentialsStore() {
            @Override
            public boolean existsByEmail(String tenantId, String email) {
                return false;
            }

            @Override
            public void save(String tenantId, String email, String encodedPassword) {
                saved[0] = true;
            }
        };
        assertThat(store.create("acme", "user@acme.test", "encoded")).isTrue();
        assertThat(saved[0]).isTrue();
    }
}

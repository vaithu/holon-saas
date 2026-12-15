package com.holonplatform.multitenant.users;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class TenantUserTest {

    @Test
    @DisplayName("builder defaults identity and lockout fields")
    void builderDefaults() {
        TenantUser user = TenantUser.builder("u1", "acme", "alice@acme.test").build();

        assertThat(user.isEmailVerified()).isFalse();
        assertThat(user.getFailedLoginAttempts()).isZero();
        assertThat(user.getLockedUntil()).isNull();
    }

    @Test
    @DisplayName("builder can mark the email verified")
    void builderEmailVerified() {
        TenantUser user = TenantUser.builder("u1", "acme", "alice@acme.test")
                .emailVerified(true)
                .build();

        assertThat(user.isEmailVerified()).isTrue();
    }

    @Test
    @DisplayName("isLockedAt reflects the lockout window")
    void isLockedAt() {
        TenantUser user = TenantUser.builder("u1", "acme", "alice@acme.test").build();
        Instant now = Instant.now();

        assertThat(user.isLockedAt(now)).isFalse();

        user.setLockedUntil(now.plusSeconds(60));
        assertThat(user.isLockedAt(now)).isTrue();

        user.setLockedUntil(now.minusSeconds(60));
        assertThat(user.isLockedAt(now)).isFalse();
    }
}

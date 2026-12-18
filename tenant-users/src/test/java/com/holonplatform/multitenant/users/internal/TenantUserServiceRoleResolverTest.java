package com.holonplatform.multitenant.users.internal;

import com.holonplatform.multitenant.TenantUserRoleResolver.ResolvedTenantUserRole;
import com.holonplatform.multitenant.users.TenantRole;
import com.holonplatform.multitenant.users.TenantUser;
import com.holonplatform.multitenant.users.TenantUserStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TenantUserServiceRoleResolverTest {

    private static TenantUser user(TenantUserStatus status) {
        return TenantUser.builder("u1", "acme", "alice@acme.com")
                .role(TenantRole.ADMIN)
                .status(status)
                .emailVerified(true)
                .build();
    }

    private static TenantUser unverifiedUser(TenantUserStatus status) {
        return TenantUser.builder("u1", "acme", "alice@acme.com")
                .role(TenantRole.ADMIN)
                .status(status)
                .emailVerified(false)
                .build();
    }

    private static TenantUserServiceRoleResolver resolverFor(TenantUser user) {
        return resolverFor(user, true);
    }

    private static TenantUserServiceRoleResolver resolverFor(TenantUser user, boolean emailVerificationRequired) {
        TenantUserDatastoreHelper helper = mock(TenantUserDatastoreHelper.class);
        when(helper.findByTenantIdAndEmailIgnoreCase(anyString(), anyString()))
                .thenReturn(Optional.ofNullable(user));
        return new TenantUserServiceRoleResolver(helper, emailVerificationRequired);
    }

    @Test
    @DisplayName("ACTIVE users resolve their role")
    void activeUser_resolvesRole() {
        Optional<ResolvedTenantUserRole> resolved =
                resolverFor(user(TenantUserStatus.ACTIVE)).resolve("acme", "alice@acme.com");
        assertThat(resolved).isPresent();
        assertThat(resolved.get().platformRole()).isEqualTo("ADMIN");
    }

    @Test
    @DisplayName("SUSPENDED users resolve no role")
    void suspendedUser_resolvesEmpty() {
        assertThat(resolverFor(user(TenantUserStatus.SUSPENDED)).resolve("acme", "alice@acme.com")).isEmpty();
    }

    @Test
    @DisplayName("REMOVED users resolve no role")
    void removedUser_resolvesEmpty() {
        assertThat(resolverFor(user(TenantUserStatus.REMOVED)).resolve("acme", "alice@acme.com")).isEmpty();
    }

    @Test
    @DisplayName("INVITED users resolve no role")
    void invitedUser_resolvesEmpty() {
        assertThat(resolverFor(user(TenantUserStatus.INVITED)).resolve("acme", "alice@acme.com")).isEmpty();
    }

    @Test
    @DisplayName("locked users resolve no role")
    void lockedUser_resolvesEmpty() {
        TenantUser locked = user(TenantUserStatus.ACTIVE);
        locked.setLockedUntil(java.time.Instant.now().plusSeconds(60));

        assertThat(resolverFor(locked).resolve("acme", "alice@acme.com")).isEmpty();
    }

    @Test
    @DisplayName("a user whose lockout window expired resolves their role again")
    void expiredLock_resolvesRole() {
        TenantUser unlocked = user(TenantUserStatus.ACTIVE);
        unlocked.setLockedUntil(java.time.Instant.now().minusSeconds(60));

        assertThat(resolverFor(unlocked).resolve("acme", "alice@acme.com")).isPresent();
    }

    @Test
    @DisplayName("ACTIVE users whose email is not verified resolve no role")
    void unverifiedUser_resolvesEmpty() {
        assertThat(resolverFor(unverifiedUser(TenantUserStatus.ACTIVE)).resolve("acme", "alice@acme.com")).isEmpty();
    }

    @Test
    @DisplayName("opting out of email-verification enforcement restores role resolution for unverified users")
    void unverifiedUser_resolvesRoleWhenEnforcementDisabled() {
        Optional<ResolvedTenantUserRole> resolved = resolverFor(unverifiedUser(TenantUserStatus.ACTIVE), false)
                .resolve("acme", "alice@acme.com");
        assertThat(resolved).isPresent();
        assertThat(resolved.get().platformRole()).isEqualTo("ADMIN");
    }
}

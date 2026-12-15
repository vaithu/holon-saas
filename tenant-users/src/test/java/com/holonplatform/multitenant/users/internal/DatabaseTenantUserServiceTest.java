package com.holonplatform.multitenant.users.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.exception.TenantMismatchException;
import com.holonplatform.multitenant.permissions.TenantPermissionService;
import com.holonplatform.multitenant.users.TenantRole;
import com.holonplatform.multitenant.users.TenantUser;
import com.holonplatform.multitenant.users.TenantUserException;
import com.holonplatform.multitenant.users.TenantUserStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class DatabaseTenantUserServiceTest {

    private static final String TENANT = "acme";

    private final Map<String, TenantUser> store = new ConcurrentHashMap<>();
    private TenantUserDatastoreHelper helper;
    private TenantPermissionService permissionService;
    private DatabaseTenantUserService service;

    @BeforeEach
    void setUp() {
        helper = mock(TenantUserDatastoreHelper.class);
        permissionService = mock(TenantPermissionService.class);

        when(helper.save(any(TenantUser.class))).thenAnswer(inv -> {
            TenantUser user = inv.getArgument(0);
            store.put(key(user.getTenantId(), user.getUserId()), user);
            return user;
        });
        when(helper.findById(anyString(), anyString())).thenAnswer(inv ->
                Optional.ofNullable(store.get(key(inv.getArgument(1), inv.getArgument(0)))));
        when(helper.findByTenantIdAndEmailIgnoreCase(anyString(), anyString())).thenAnswer(inv -> {
            String tenantId = inv.getArgument(0);
            String normalizedEmail = inv.getArgument(1);
            return store.values().stream()
                    .filter(u -> u.getTenantId().equals(tenantId) && u.getEmail().equals(normalizedEmail))
                    .findFirst();
        });
        when(helper.findByTenantId(anyString())).thenAnswer(inv -> {
            String tenantId = inv.getArgument(0);
            return store.values().stream().filter(u -> u.getTenantId().equals(tenantId)).toList();
        });
        when(helper.findByTenantIdAndRole(anyString(), any(TenantRole.class))).thenAnswer(inv -> {
            String tenantId = inv.getArgument(0);
            TenantRole role = inv.getArgument(1);
            return store.values().stream()
                    .filter(u -> u.getTenantId().equals(tenantId) && u.getRole() == role)
                    .toList();
        });
        when(helper.findByTenantIdAndStatus(anyString(), any(TenantUserStatus.class))).thenAnswer(inv -> {
            String tenantId = inv.getArgument(0);
            TenantUserStatus status = inv.getArgument(1);
            return store.values().stream()
                    .filter(u -> u.getTenantId().equals(tenantId) && u.getStatus() == status)
                    .toList();
        });
        when(helper.countByTenantIdAndStatus(anyString(), any(TenantUserStatus.class))).thenAnswer(inv -> {
            String tenantId = inv.getArgument(0);
            TenantUserStatus status = inv.getArgument(1);
            return store.values().stream()
                    .filter(u -> u.getTenantId().equals(tenantId) && u.getStatus() == status)
                    .count();
        });
        when(helper.deleteByTenantId(anyString())).thenAnswer(inv -> {
            String tenantId = inv.getArgument(0);
            List<String> keys = store.values().stream()
                    .filter(u -> u.getTenantId().equals(tenantId))
                    .map(u -> key(tenantId, u.getUserId()))
                    .toList();
            keys.forEach(store::remove);
            return (long) keys.size();
        });

        service = new DatabaseTenantUserService(helper, permissionService);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    private static String key(String tenantId, String userId) {
        return tenantId + "::" + userId;
    }

    private TenantUser addUser(String userId, String email, TenantRole role, TenantUserStatus status) {
        TenantUser user = TenantUser.builder(userId, TENANT, email.toLowerCase())
                .role(role).status(status).build();
        store.put(key(TENANT, userId), user);
        return user;
    }

    private static void authenticateAs(String email) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(email, "n/a", List.of()));
    }

    // ── Cache invalidation ────────────────────────────────────────────────────

    @Test
    @DisplayName("suspend invalidates the permission cache for that user")
    void suspend_invalidatesPermissionCache() {
        addUser("u1", "user@example.com", TenantRole.MEMBER, TenantUserStatus.ACTIVE);

        service.suspend(TENANT, "u1");

        verify(permissionService).invalidateUserCache(TENANT, "user@example.com");
        assertThat(store.get(key(TENANT, "u1")).getStatus()).isEqualTo(TenantUserStatus.SUSPENDED);
    }

    @Test
    @DisplayName("remove invalidates the permission cache for that user")
    void remove_invalidatesPermissionCache() {
        addUser("u1", "user@example.com", TenantRole.MEMBER, TenantUserStatus.ACTIVE);

        service.remove(TENANT, "u1");

        verify(permissionService).invalidateUserCache(TENANT, "user@example.com");
        assertThat(store.get(key(TENANT, "u1")).getStatus()).isEqualTo(TenantUserStatus.REMOVED);
    }

    @Test
    @DisplayName("changeRole invalidates the permission cache for that user")
    void changeRole_invalidatesPermissionCache() {
        addUser("owner", "owner@example.com", TenantRole.OWNER, TenantUserStatus.ACTIVE);
        addUser("u1", "user@example.com", TenantRole.MEMBER, TenantUserStatus.ACTIVE);
        authenticateAs("owner@example.com");

        service.changeRole(TENANT, "u1", TenantRole.ADMIN);

        verify(permissionService).invalidateUserCache(TENANT, "user@example.com");
    }

    // ── Role escalation ───────────────────────────────────────────────────────

    @Test
    @DisplayName("an ADMIN cannot promote a member to OWNER")
    void changeRole_adminCannotPromoteToOwner() {
        addUser("admin", "admin@example.com", TenantRole.ADMIN, TenantUserStatus.ACTIVE);
        addUser("u1", "user@example.com", TenantRole.MEMBER, TenantUserStatus.ACTIVE);
        authenticateAs("admin@example.com");

        assertThatThrownBy(() -> service.changeRole(TENANT, "u1", TenantRole.OWNER))
                .isInstanceOf(TenantUserException.class);
        assertThat(store.get(key(TENANT, "u1")).getRole()).isEqualTo(TenantRole.MEMBER);
    }

    @Test
    @DisplayName("self-promotion is rejected")
    void changeRole_forbidsSelfPromotion() {
        addUser("admin", "admin@example.com", TenantRole.ADMIN, TenantUserStatus.ACTIVE);
        authenticateAs("admin@example.com");

        assertThatThrownBy(() -> service.changeRole(TENANT, "admin", TenantRole.OWNER))
                .isInstanceOf(TenantUserException.class);
    }

    @Test
    @DisplayName("an OWNER can promote a member to ADMIN")
    void changeRole_ownerCanPromoteMember() {
        addUser("owner", "owner@example.com", TenantRole.OWNER, TenantUserStatus.ACTIVE);
        addUser("u1", "user@example.com", TenantRole.MEMBER, TenantUserStatus.ACTIVE);
        authenticateAs("owner@example.com");

        TenantUser updated = service.changeRole(TENANT, "u1", TenantRole.ADMIN);

        assertThat(updated.getRole()).isEqualTo(TenantRole.ADMIN);
    }

    @Test
    @DisplayName("an ADMIN cannot demote an OWNER")
    void changeRole_adminCannotDemoteOwner() {
        addUser("owner", "owner@example.com", TenantRole.OWNER, TenantUserStatus.ACTIVE);
        addUser("owner2", "owner2@example.com", TenantRole.OWNER, TenantUserStatus.ACTIVE);
        addUser("admin", "admin@example.com", TenantRole.ADMIN, TenantUserStatus.ACTIVE);
        authenticateAs("admin@example.com");

        assertThatThrownBy(() -> service.changeRole(TENANT, "owner", TenantRole.ADMIN))
                .isInstanceOf(TenantUserException.class);
    }

    @Test
    @DisplayName("sole-owner guard ignores REMOVED owner rows")
    void soleOwnerGuard_ignoresRemovedOwners() {
        addUser("old-owner", "old@example.com", TenantRole.OWNER, TenantUserStatus.REMOVED);
        addUser("owner", "owner@example.com", TenantRole.OWNER, TenantUserStatus.ACTIVE);

        assertThatThrownBy(() -> service.remove(TENANT, "owner"))
                .isInstanceOf(TenantUserException.class);
        assertThat(store.get(key(TENANT, "owner")).getStatus()).isEqualTo(TenantUserStatus.ACTIVE);
    }

    @Test
    @DisplayName("sole-owner guard blocks demotion when other owners are REMOVED")
    void soleOwnerGuard_blocksDemotion() {
        addUser("old-owner", "old@example.com", TenantRole.OWNER, TenantUserStatus.REMOVED);
        addUser("owner", "owner@example.com", TenantRole.OWNER, TenantUserStatus.ACTIVE);
        authenticateAs("owner@example.com");

        assertThatThrownBy(() -> service.changeRole(TENANT, "owner", TenantRole.ADMIN))
                .isInstanceOf(TenantUserException.class);
    }

    // ── Reads / filters / email ───────────────────────────────────────────────

    @Test
    @DisplayName("findByRole excludes REMOVED users")
    void findByRole_excludesRemoved() {
        addUser("u1", "a@example.com", TenantRole.MEMBER, TenantUserStatus.ACTIVE);
        addUser("u2", "b@example.com", TenantRole.MEMBER, TenantUserStatus.REMOVED);

        List<TenantUser> members = service.findByRole(TENANT, TenantRole.MEMBER, 0, 10);

        assertThat(members).extracting(TenantUser::getUserId).containsExactly("u1");
    }

    @Test
    @DisplayName("email lookups are case-insensitive")
    void findByEmail_isCaseInsensitive() {
        addUser("u1", "user@example.com", TenantRole.MEMBER, TenantUserStatus.ACTIVE);

        assertThat(service.findByEmail(TENANT, "USER@Example.COM")).isPresent();
    }

    @Test
    @DisplayName("count excludes REMOVED users")
    void count_excludesRemoved() {
        addUser("u1", "a@example.com", TenantRole.MEMBER, TenantUserStatus.ACTIVE);
        addUser("u2", "b@example.com", TenantRole.MEMBER, TenantUserStatus.REMOVED);

        assertThat(service.count(TENANT)).isEqualTo(1);
    }

    // ── deleteAll ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("deleteAll bulk-deletes every user row for the tenant")
    void deleteAll_bulkDeletesAllRows() {
        addUser("u1", "a@example.com", TenantRole.MEMBER, TenantUserStatus.ACTIVE);
        addUser("u2", "b@example.com", TenantRole.MEMBER, TenantUserStatus.SUSPENDED);

        service.deleteAll(TENANT);

        assertThat(store).isEmpty();
        verify(helper, times(1)).deleteByTenantId(TENANT);
    }

    // ── Tenant scope ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("a mismatched tenant id is rejected")
    void tenantMismatch_isRejected() {
        TenantContext.set(TenantDetails.builder("other").build());

        assertThatThrownBy(() -> service.findById(TENANT, "u1"))
                .isInstanceOf(TenantMismatchException.class);
    }
}

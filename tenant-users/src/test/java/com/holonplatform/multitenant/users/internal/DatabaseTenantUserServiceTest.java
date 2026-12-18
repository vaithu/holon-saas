package com.holonplatform.multitenant.users.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.exception.TenantMismatchException;
import com.holonplatform.multitenant.permissions.SystemPermissionContext;
import com.holonplatform.multitenant.permissions.TenantPermissionService;
import com.holonplatform.multitenant.permissions.audit.TenantAccessChangeEvent;
import com.holonplatform.multitenant.permissions.audit.TenantAccessChangeType;
import com.holonplatform.multitenant.users.TenantRole;
import com.holonplatform.multitenant.users.TenantUser;
import com.holonplatform.multitenant.users.TenantUserException;
import com.holonplatform.multitenant.users.TenantUserStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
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
    private final List<Object> publishedEvents = new ArrayList<>();
    private TenantUserDatastoreHelper helper;
    private TenantPermissionService permissionService;
    private DatabaseTenantUserService service;

    @BeforeEach
    void setUp() {
        // Every tenant-scoped method refuses a caller-supplied tenant id when nothing is bound,
        // so a test starts with the tenant it acts on. Tests that need another binding set it.
        TenantContext.set(TenantDetails.builder(TENANT).build());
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

        ApplicationEventPublisher eventPublisher = publishedEvents::add;
        service = new DatabaseTenantUserService(helper, permissionService,
                DatabaseTenantUserService.DEFAULT_MAX_FAILED_LOGIN_ATTEMPTS,
                DatabaseTenantUserService.DEFAULT_LOCKOUT_DURATION,
                eventPublisher);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
        publishedEvents.clear();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private List<TenantAccessChangeEvent> accessEvents() {
        return publishedEvents.stream()
                .filter(TenantAccessChangeEvent.class::isInstance)
                .map(TenantAccessChangeEvent.class::cast)
                .toList();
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
        addUser("owner", "owner@example.com", TenantRole.OWNER, TenantUserStatus.ACTIVE);
        addUser("u1", "user@example.com", TenantRole.MEMBER, TenantUserStatus.ACTIVE);
        authenticateAs("owner@example.com");

        service.suspend(TENANT, "u1");

        verify(permissionService).invalidateUserCache(TENANT, "user@example.com");
        assertThat(store.get(key(TENANT, "u1")).getStatus()).isEqualTo(TenantUserStatus.SUSPENDED);
    }

    @Test
    @DisplayName("remove invalidates the permission cache for that user")
    void remove_invalidatesPermissionCache() {
        addUser("owner", "owner@example.com", TenantRole.OWNER, TenantUserStatus.ACTIVE);
        addUser("u1", "user@example.com", TenantRole.MEMBER, TenantUserStatus.ACTIVE);
        authenticateAs("owner@example.com");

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

    // ── Actor-rank rule on activate / suspend / remove ────────────────────────

    @Test
    @DisplayName("an ADMIN cannot suspend an OWNER")
    void suspend_adminCannotSuspendOwner() {
        // A second OWNER, so the sole-owner guard (which runs first and would reject the call for
        // an unrelated reason) does not mask the rank rule this test is about.
        addUser("owner", "owner@example.com", TenantRole.OWNER, TenantUserStatus.ACTIVE);
        addUser("owner2", "owner2@example.com", TenantRole.OWNER, TenantUserStatus.ACTIVE);
        addUser("admin", "admin@example.com", TenantRole.ADMIN, TenantUserStatus.ACTIVE);
        authenticateAs("admin@example.com");

        assertThatThrownBy(() -> service.suspend(TENANT, "owner"))
                .isInstanceOf(TenantUserException.class)
                .hasMessageContaining("Actor role ADMIN");
        assertThat(store.get(key(TENANT, "owner")).getStatus()).isEqualTo(TenantUserStatus.ACTIVE);
    }

    @Test
    @DisplayName("an ADMIN cannot remove an OWNER (even when another OWNER exists)")
    void remove_adminCannotRemoveOwner() {
        addUser("owner", "owner@example.com", TenantRole.OWNER, TenantUserStatus.ACTIVE);
        addUser("owner2", "owner2@example.com", TenantRole.OWNER, TenantUserStatus.ACTIVE);
        addUser("admin", "admin@example.com", TenantRole.ADMIN, TenantUserStatus.ACTIVE);
        authenticateAs("admin@example.com");

        assertThatThrownBy(() -> service.remove(TENANT, "owner"))
                .isInstanceOf(TenantUserException.class)
                .hasMessageContaining("Actor role ADMIN");
        assertThat(store.get(key(TENANT, "owner")).getStatus()).isEqualTo(TenantUserStatus.ACTIVE);
    }

    @Test
    @DisplayName("an ADMIN cannot activate a suspended OWNER")
    void activate_adminCannotActivateOwner() {
        addUser("owner", "owner@example.com", TenantRole.OWNER, TenantUserStatus.SUSPENDED);
        addUser("admin", "admin@example.com", TenantRole.ADMIN, TenantUserStatus.ACTIVE);
        authenticateAs("admin@example.com");

        assertThatThrownBy(() -> service.activate(TENANT, "owner"))
                .isInstanceOf(TenantUserException.class)
                .hasMessageContaining("Actor role ADMIN");
        assertThat(store.get(key(TENANT, "owner")).getStatus()).isEqualTo(TenantUserStatus.SUSPENDED);
    }

    @Test
    @DisplayName("an OWNER can suspend and activate a lower-ranked member")
    void suspendAndActivate_ownerCanManageMember() {
        addUser("owner", "owner@example.com", TenantRole.OWNER, TenantUserStatus.ACTIVE);
        addUser("u1", "user@example.com", TenantRole.MEMBER, TenantUserStatus.ACTIVE);
        authenticateAs("owner@example.com");

        assertThat(service.suspend(TENANT, "u1").getStatus()).isEqualTo(TenantUserStatus.SUSPENDED);
        assertThat(service.activate(TENANT, "u1").getStatus()).isEqualTo(TenantUserStatus.ACTIVE);
    }

    @Test
    @DisplayName("the sole OWNER cannot suspend themselves")
    void suspend_soleOwner_selfTargetingIsBlocked() {
        addUser("owner", "owner@example.com", TenantRole.OWNER, TenantUserStatus.ACTIVE);
        authenticateAs("owner@example.com");

        assertThatThrownBy(() -> service.suspend(TENANT, "owner"))
                .isInstanceOf(TenantUserException.class)
                .hasMessageContaining("sole OWNER");
        assertThat(store.get(key(TENANT, "owner")).getStatus()).isEqualTo(TenantUserStatus.ACTIVE);
    }

    @Test
    @DisplayName("the sole OWNER cannot remove themselves")
    void remove_soleOwner_selfTargetingIsBlocked() {
        addUser("owner", "owner@example.com", TenantRole.OWNER, TenantUserStatus.ACTIVE);
        authenticateAs("owner@example.com");

        assertThatThrownBy(() -> service.remove(TENANT, "owner"))
                .isInstanceOf(TenantUserException.class)
                .hasMessageContaining("sole OWNER");
        assertThat(store.get(key(TENANT, "owner")).getStatus()).isEqualTo(TenantUserStatus.ACTIVE);
    }

    @Test
    @DisplayName("a non-sole OWNER can suspend themselves (rank rule is not a self-exemption)")
    void suspend_nonSoleOwner_selfAllowed() {
        addUser("owner", "owner@example.com", TenantRole.OWNER, TenantUserStatus.ACTIVE);
        addUser("owner2", "owner2@example.com", TenantRole.OWNER, TenantUserStatus.ACTIVE);
        authenticateAs("owner@example.com");

        assertThat(service.suspend(TENANT, "owner").getStatus()).isEqualTo(TenantUserStatus.SUSPENDED);
    }

    @Test
    @DisplayName("a system call bypasses the actor-rank check but not the sole-OWNER guard")
    void systemCall_bypassesRankButNotSoleOwnerGuard() {
        addUser("owner", "owner@example.com", TenantRole.OWNER, TenantUserStatus.ACTIVE);
        addUser("owner2", "owner2@example.com", TenantRole.OWNER, TenantUserStatus.ACTIVE);

        // No authenticated actor at all: only a deliberate system scope may proceed.
        assertThatThrownBy(() -> service.suspend(TENANT, "owner"))
                .isInstanceOf(TenantUserException.class)
                .hasMessageContaining("authenticated");

        SystemPermissionContext.runAsSystem(() -> {
            TenantUser suspended = service.suspend(TENANT, "owner2");
            assertThat(suspended.getStatus()).isEqualTo(TenantUserStatus.SUSPENDED);
        });

        // Even in system scope the last remaining OWNER cannot be suspended.
        SystemPermissionContext.runAsSystem(() -> service.remove(TENANT, "owner2"));
        SystemPermissionContext.runAsSystem(() -> {
            assertThatThrownBy(() -> service.suspend(TENANT, "owner"))
                    .isInstanceOf(TenantUserException.class)
                    .hasMessageContaining("sole OWNER");
        });
    }

    // ── Access-change audit events ─────────────────────────────────────────────

    @Test
    @DisplayName("invite publishes USER_ADDED with the user id as subject and system as actor")
    void invite_publishesUserAddedEvent() {
        service.invite(TENANT, "u1", "User@Example.com", TenantRole.MEMBER);

        assertThat(accessEvents()).singleElement().satisfies(event -> {
            assertThat(event.getTenantId()).isEqualTo(TENANT);
            assertThat(event.getType()).isEqualTo(TenantAccessChangeType.USER_ADDED);
            assertThat(event.getSubject()).isEqualTo("u1");
            assertThat(event.getActor()).isEqualTo("system");
        });
    }

    @Test
    @DisplayName("invite refuses to create a membership ranked above the authenticated actor")
    void invite_rejectsRoleAboveActor() {
        addUser("u1", "user@example.com", TenantRole.MEMBER, TenantUserStatus.ACTIVE);
        authenticateAs("user@example.com");

        assertThatThrownBy(() -> service.invite(TENANT, "u2", "u2@example.com", TenantRole.OWNER))
                .isInstanceOf(TenantUserException.class)
                .hasMessageContaining("cannot invite a OWNER user");
        assertThat(store).doesNotContainKey(key(TENANT, "u2"));
    }

    @Test
    @DisplayName("invite allows a role at or below the authenticated actor")
    void invite_allowsRoleAtOrBelowActor() {
        addUser("admin", "admin@example.com", TenantRole.ADMIN, TenantUserStatus.ACTIVE);
        authenticateAs("admin@example.com");

        assertThat(service.invite(TENANT, "u2", "u2@example.com", TenantRole.ADMIN).getRole())
                .isEqualTo(TenantRole.ADMIN);
        assertThat(service.invite(TENANT, "u3", "u3@example.com", TenantRole.MEMBER).getRole())
                .isEqualTo(TenantRole.MEMBER);
    }

    @Test
    @DisplayName("a system call may invite any role")
    void invite_systemCallBypassesRankCheck() {
        SystemPermissionContext.runAsSystem(() ->
                assertThat(service.invite(TENANT, "u2", "u2@example.com", TenantRole.OWNER).getRole())
                        .isEqualTo(TenantRole.OWNER));
    }

    @Test
    @DisplayName("acceptInvitation publishes USER_ADDED")
    void acceptInvitation_publishesUserAddedEvent() {
        service.acceptInvitation(TENANT, "u1", "user@example.com", TenantRole.MEMBER, null);

        assertThat(accessEvents()).singleElement().satisfies(event -> {
            assertThat(event.getType()).isEqualTo(TenantAccessChangeType.USER_ADDED);
            assertThat(event.getSubject()).isEqualTo("u1");
        });
    }

    @Test
    @DisplayName("activate, suspend and remove publish the matching membership event with the actor")
    void lifecycle_publishesMatchingEvents() {
        addUser("owner", "owner@example.com", TenantRole.OWNER, TenantUserStatus.ACTIVE);
        addUser("u1", "user@example.com", TenantRole.MEMBER, TenantUserStatus.ACTIVE);
        authenticateAs("owner@example.com");

        service.suspend(TENANT, "u1");
        service.activate(TENANT, "u1");
        service.remove(TENANT, "u1");

        assertThat(accessEvents())
                .extracting(TenantAccessChangeEvent::getType, TenantAccessChangeEvent::getSubject)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                TenantAccessChangeType.USER_SUSPENDED, "u1"),
                        org.assertj.core.groups.Tuple.tuple(
                                TenantAccessChangeType.USER_ACTIVATED, "u1"),
                        org.assertj.core.groups.Tuple.tuple(
                                TenantAccessChangeType.USER_REMOVED, "u1"));
        assertThat(accessEvents()).extracting(TenantAccessChangeEvent::getActor)
                .containsOnly("owner@example.com");
    }

    @Test
    @DisplayName("changeRole publishes USER_ROLE_CHANGED with the role transition")
    void changeRole_publishesRoleChangedEvent() {
        addUser("owner", "owner@example.com", TenantRole.OWNER, TenantUserStatus.ACTIVE);
        addUser("u1", "user@example.com", TenantRole.MEMBER, TenantUserStatus.ACTIVE);
        authenticateAs("owner@example.com");

        service.changeRole(TENANT, "u1", TenantRole.ADMIN);

        assertThat(accessEvents()).singleElement().satisfies(event -> {
            assertThat(event.getType()).isEqualTo(TenantAccessChangeType.USER_ROLE_CHANGED);
            assertThat(event.getSubject()).isEqualTo("u1");
            assertThat(event.getDetail()).contains("MEMBER").contains("ADMIN");
            assertThat(event.getActor()).isEqualTo("owner@example.com");
        });
    }

    @Test
    @DisplayName("events are published only after the active transaction commits")
    void events_arePublishedAfterCommitOnly() {
        addUser("owner", "owner@example.com", TenantRole.OWNER, TenantUserStatus.ACTIVE);
        addUser("u1", "user@example.com", TenantRole.MEMBER, TenantUserStatus.ACTIVE);
        authenticateAs("owner@example.com");
        TransactionSynchronizationManager.initSynchronization();

        service.changeRole(TENANT, "u1", TenantRole.ADMIN);
        assertThat(accessEvents()).isEmpty();

        List<TransactionSynchronization> syncs =
                TransactionSynchronizationManager.getSynchronizations();
        assertThat(syncs).isNotEmpty();
        syncs.forEach(TransactionSynchronization::afterCommit);

        assertThat(accessEvents()).hasSize(1);
        assertThat(accessEvents().get(0).getType())
                .isEqualTo(TenantAccessChangeType.USER_ROLE_CHANGED);
    }

    @Test
    @DisplayName("a rolled-back transaction publishes no event")
    void events_areNotPublishedOnRollback() {
        addUser("u1", "user@example.com", TenantRole.MEMBER, TenantUserStatus.ACTIVE);
        TransactionSynchronizationManager.initSynchronization();

        service.invite(TENANT, "u2", "u2@example.com", TenantRole.MEMBER);
        assertThat(accessEvents()).isEmpty();

        List<TransactionSynchronization> syncs =
                TransactionSynchronizationManager.getSynchronizations();
        syncs.forEach(sync ->
                sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        assertThat(accessEvents()).isEmpty();
    }
}

package com.holonplatform.multitenant.users.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.permissions.TenantPermissionService;
import com.holonplatform.multitenant.users.TenantRole;
import com.holonplatform.multitenant.users.TenantUser;
import com.holonplatform.multitenant.users.TenantUserException;
import com.holonplatform.multitenant.users.TenantUserStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DatabaseTenantUserServiceIdentityTest {

    private static final String TENANT = "acme";
    private static final String EMAIL = "alice@acme.test";

    private final Map<String, TenantUser> store = new ConcurrentHashMap<>();
    private TenantUserDatastoreHelper helper;
    private DatabaseTenantUserService service;

    @BeforeEach
    void setUp() {
        TenantContext.set(TenantDetails.builder(TENANT).build());
        helper = mock(TenantUserDatastoreHelper.class);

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

        service = new DatabaseTenantUserService(helper, mock(TenantPermissionService.class),
                3, Duration.ofMinutes(10));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private static String key(String tenantId, String userId) {
        return tenantId + "::" + userId;
    }

    private TenantUser addUser(String userId, TenantUserStatus status, boolean emailVerified) {
        TenantUser user = TenantUser.builder(userId, TENANT, EMAIL)
                .role(TenantRole.MEMBER)
                .status(status)
                .emailVerified(emailVerified)
                .build();
        store.put(key(TENANT, userId), user);
        return user;
    }

    // ── Email verification ────────────────────────────────────────────────────

    @Test
    @DisplayName("acceptInvitation marks the email verified")
    void acceptInvitation_marksEmailVerified() {
        TenantUser created = service.acceptInvitation(TENANT, "u1", "Alice@Acme.Test",
                TenantRole.OWNER, null);

        assertThat(created.isEmailVerified()).isTrue();
        assertThat(store.get(key(TENANT, "u1")).isEmailVerified()).isTrue();
        assertThat(service.isEmailVerified(TENANT, EMAIL.toUpperCase())).isTrue();
    }

    @Test
    @DisplayName("invite leaves the email unverified")
    void invite_leavesEmailUnverified() {
        TenantUser invited = service.invite(TENANT, "u1", EMAIL, TenantRole.MEMBER);

        assertThat(invited.isEmailVerified()).isFalse();
        assertThat(service.isEmailVerified(TENANT, EMAIL)).isFalse();
    }

    @Test
    @DisplayName("markEmailVerified persists true and is idempotent")
    void markEmailVerified_setsFlag() {
        addUser("u1", TenantUserStatus.ACTIVE, false);

        service.markEmailVerified(TENANT, "ALICE@ACME.TEST");

        assertThat(store.get(key(TENANT, "u1")).isEmailVerified()).isTrue();
        assertThat(service.isEmailVerified(TENANT, EMAIL)).isTrue();
        service.markEmailVerified(TENANT, EMAIL); // idempotent, must not throw
        assertThat(store.get(key(TENANT, "u1")).isEmailVerified()).isTrue();
    }

    @Test
    @DisplayName("markEmailVerified fails closed for an unknown account")
    void markEmailVerified_unknownAccountThrows() {
        assertThatThrownBy(() -> service.markEmailVerified(TENANT, "nobody@acme.test"))
                .isInstanceOf(TenantUserException.class);
    }

    @Test
    @DisplayName("isEmailVerified is false for an unknown account")
    void isEmailVerified_unknownAccountFalse() {
        assertThat(service.isEmailVerified(TENANT, "nobody@acme.test")).isFalse();
    }

    // ── Login lockout ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("recordFailedLogin increments attempts and locks at the configured threshold")
    void recordFailedLogin_locksAtThreshold() {
        addUser("u1", TenantUserStatus.ACTIVE, true);

        service.recordFailedLogin(TENANT, EMAIL);
        assertThat(store.get(key(TENANT, "u1")).getFailedLoginAttempts()).isEqualTo(1);
        assertThat(service.isLocked(TENANT, EMAIL)).isFalse();

        service.recordFailedLogin(TENANT, EMAIL);
        assertThat(store.get(key(TENANT, "u1")).getFailedLoginAttempts()).isEqualTo(2);
        assertThat(service.isLocked(TENANT, EMAIL)).isFalse();

        service.recordFailedLogin(TENANT, EMAIL);
        TenantUser locked = store.get(key(TENANT, "u1"));
        assertThat(locked.getFailedLoginAttempts()).isEqualTo(3);
        assertThat(locked.getLockedUntil()).isNotNull().isAfter(Instant.now());
        assertThat(service.isLocked(TENANT, EMAIL)).isTrue();
    }

    @Test
    @DisplayName("recordFailedLogin does not extend an existing lock")
    void recordFailedLogin_doesNotExtendExistingLock() {
        TenantUser user = addUser("u1", TenantUserStatus.ACTIVE, true);
        Instant lockedUntil = Instant.now().plusSeconds(120);
        user.setLockedUntil(lockedUntil);
        user.setFailedLoginAttempts(2);

        service.recordFailedLogin(TENANT, EMAIL);

        assertThat(user.getLockedUntil()).isEqualTo(lockedUntil);
        assertThat(user.getFailedLoginAttempts()).isEqualTo(2);
    }

    @Test
    @DisplayName("isLocked is false once the lockout window expired")
    void isLocked_expiredWindowIsFalse() {
        TenantUser user = addUser("u1", TenantUserStatus.ACTIVE, true);
        user.setLockedUntil(Instant.now().minusSeconds(1));

        assertThat(service.isLocked(TENANT, EMAIL)).isFalse();
    }

    @Test
    @DisplayName("recordFailedLogin ignores unknown accounts")
    void recordFailedLogin_unknownAccountNoOp() {
        service.recordFailedLogin(TENANT, "nobody@acme.test");

        assertThat(store).isEmpty();
        assertThat(service.isLocked(TENANT, "nobody@acme.test")).isFalse();
    }

    @Test
    @DisplayName("recordLogin resets the failed-attempt counter and lockout marker")
    void recordLogin_resetsLockoutState() {
        TenantUser user = addUser("u1", TenantUserStatus.ACTIVE, true);
        user.setFailedLoginAttempts(3);
        user.setLockedUntil(Instant.now().plusSeconds(300));

        service.recordLogin(TENANT, "u1");

        assertThat(user.getFailedLoginAttempts()).isZero();
        assertThat(user.getLockedUntil()).isNull();
        assertThat(user.getLastLoginAt()).isNotNull();
    }
}

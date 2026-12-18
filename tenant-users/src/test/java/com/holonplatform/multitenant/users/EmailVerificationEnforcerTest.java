package com.holonplatform.multitenant.users;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.permissions.SystemPermissionContext;
import com.holonplatform.multitenant.users.internal.DatabaseTenantUserService;
import com.holonplatform.multitenant.users.internal.DefaultEmailVerificationService;
import com.holonplatform.multitenant.users.internal.EmailVerificationTokenDatastoreHelper;
import com.holonplatform.multitenant.users.internal.TenantUserDatastoreHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.AuthenticationException;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EmailVerificationEnforcerTest {

    private static final String TENANT = "acme";
    private static final String EMAIL = "alice@acme.test";

    private final TenantDetails tenant = TenantDetails.builder(TENANT).build();
    private final Map<String, TenantUser> store = new ConcurrentHashMap<>();
    private final Map<String, EmailVerificationToken> tokens = new ConcurrentHashMap<>();
    private TenantUserDatastoreHelper helper;
    private TenantUserService userService;

    @BeforeEach
    void setUp() {
        helper = mock(TenantUserDatastoreHelper.class);
        when(helper.save(any(TenantUser.class))).thenAnswer(inv -> {
            TenantUser user = inv.getArgument(0);
            store.put(key(user.getTenantId(), user.getUserId()), user);
            return user;
        });
        when(helper.findByTenantIdAndEmailIgnoreCase(anyString(), anyString())).thenAnswer(inv -> {
            String tenantId = inv.getArgument(0);
            String email = inv.getArgument(1);
            return store.values().stream()
                    .filter(u -> u.getTenantId().equals(tenantId) && u.getEmail().equalsIgnoreCase(email))
                    .findFirst();
        });
        when(helper.findById(anyString(), anyString())).thenAnswer(inv ->
                Optional.ofNullable(store.get(key(inv.getArgument(1), inv.getArgument(0)))));
        userService = new DatabaseTenantUserService(helper, null, 5, Duration.ofMinutes(15));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private static String key(String tenantId, String userId) {
        return tenantId + "::" + userId;
    }

    private TenantUser addUser(String userId, String email, TenantUserStatus status, boolean verified) {
        TenantUser user = TenantUser.builder(userId, TENANT, email)
                .role(TenantRole.MEMBER)
                .status(status)
                .emailVerified(verified)
                .build();
        store.put(key(TENANT, userId), user);
        return user;
    }

    private EmailVerificationTokenDatastoreHelper mockTokenHelper() {
        EmailVerificationTokenDatastoreHelper tokenHelper = mock(EmailVerificationTokenDatastoreHelper.class);
        when(tokenHelper.findByHash(anyString())).thenAnswer(inv ->
                Optional.ofNullable(tokens.get(inv.getArgument(0, String.class))));
        when(tokenHelper.consume(anyString(), any(Instant.class))).thenAnswer(inv -> {
            String hash = inv.getArgument(0, String.class);
            Instant now = inv.getArgument(1, Instant.class);
            EmailVerificationToken token = tokens.get(hash);
            if (token == null || token.getUsedAt() != null || token.getInvalidatedAt() != null) {
                return false;
            }
            token.setUsedAt(now);
            return true;
        });
        doAnswer(inv -> {
            EmailVerificationToken token = inv.getArgument(0);
            tokens.values().stream()
                    .filter(t -> t.getTenantId().equals(token.getTenantId())
                            && t.getEmail().equalsIgnoreCase(token.getEmail())
                            && t.getUsedAt() == null
                            && t.getInvalidatedAt() == null)
                    .forEach(t -> t.setInvalidatedAt(token.getCreatedAt()));
            tokens.put(token.getTokenHash(), token);
            return null;
        }).when(tokenHelper).replaceActiveToken(any(EmailVerificationToken.class));
        return tokenHelper;
    }

    @Test
    @DisplayName("an unverified user is refused with a distinct authentication exception")
    void unverifiedUser_isRefused() {
        addUser("u1", EMAIL, TenantUserStatus.ACTIVE, false);
        EmailVerificationEnforcer enforcer = new EmailVerificationEnforcer(userService, true);

        assertThatThrownBy(() -> enforcer.checkAuthenticationAllowed(tenant, EMAIL))
                .isInstanceOf(EmailNotVerifiedException.class)
                .isInstanceOf(AuthenticationException.class)
                .hasMessageNotContaining(EMAIL)
                .hasMessageNotContaining(TENANT);
    }

    @Test
    @DisplayName("a verified user is accepted")
    void verifiedUser_isAccepted() {
        addUser("u1", EMAIL, TenantUserStatus.ACTIVE, true);
        EmailVerificationEnforcer enforcer = new EmailVerificationEnforcer(userService, true);

        assertThatCode(() -> enforcer.checkAuthenticationAllowed(tenant, EMAIL))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("unknown or removed memberships are refused (fail closed)")
    void missingOrRemovedMembership_isRefused() {
        EmailVerificationEnforcer enforcer = new EmailVerificationEnforcer(userService, true);

        assertThatThrownBy(() -> enforcer.checkAuthenticationAllowed(tenant, "nobody@acme.test"))
                .isInstanceOf(EmailNotVerifiedException.class);

        addUser("u2", "bob@acme.test", TenantUserStatus.REMOVED, true);
        assertThatThrownBy(() -> enforcer.checkAuthenticationAllowed(tenant, "bob@acme.test"))
                .isInstanceOf(EmailNotVerifiedException.class);
    }

    @Test
    @DisplayName("opting out restores the previous behaviour")
    void optOut_allowsUnverified() {
        addUser("u1", EMAIL, TenantUserStatus.ACTIVE, false);
        EmailVerificationEnforcer enforcer = new EmailVerificationEnforcer(userService, false);

        assertThat(enforcer.isRequired()).isFalse();
        assertThatCode(() -> enforcer.checkAuthenticationAllowed(tenant, EMAIL))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("the check binds the tenant for the lookup and restores the caller's context")
    void tenantContext_isRestored() {
        addUser("u1", EMAIL, TenantUserStatus.ACTIVE, true);
        EmailVerificationEnforcer enforcer = new EmailVerificationEnforcer(userService, true);

        assertThat(TenantContext.isSet()).isFalse();
        enforcer.checkAuthenticationAllowed(tenant, EMAIL);
        assertThat(TenantContext.isSet()).isFalse();

        TenantDetails outer = TenantDetails.builder("other").build();
        TenantContext.set(outer);
        enforcer.checkAuthenticationAllowed(tenant, EMAIL);
        assertThat(TenantContext.get()).contains(outer);
    }

    @Test
    @DisplayName("the verification flow still completes and flips the user to verified")
    void verificationFlow_flipsUserToVerified() {
        addUser("u1", EMAIL, TenantUserStatus.ACTIVE, false);
        EmailVerificationEnforcer enforcer = new EmailVerificationEnforcer(userService, true);
        DefaultEmailVerificationService verification = new DefaultEmailVerificationService(
                mockTokenHelper(), helper, userService, null, Duration.ofHours(1));
        TenantContext.set(tenant);

        assertThatThrownBy(() -> enforcer.checkAuthenticationAllowed(tenant, EMAIL))
                .isInstanceOf(EmailNotVerifiedException.class);

        String token = verification.requestVerification(TENANT, EMAIL);
        verification.confirmVerification(TENANT, token);

        assertThat(store.get(key(TENANT, "u1")).isEmailVerified()).isTrue();
        assertThatCode(() -> enforcer.checkAuthenticationAllowed(tenant, EMAIL))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("an admin-created user stays refused until explicitly marked verified")
    void adminCreatedUser_requiresExplicitVerification() {
        TenantContext.set(tenant);
        userService.invite(TENANT, "u1", EMAIL, TenantRole.MEMBER);
        SystemPermissionContext.callAsSystem(() -> userService.activate(TENANT, "u1"));

        EmailVerificationEnforcer enforcer = new EmailVerificationEnforcer(userService, true);
        assertThat(store.get(key(TENANT, "u1")).getStatus()).isEqualTo(TenantUserStatus.ACTIVE);
        assertThatThrownBy(() -> enforcer.checkAuthenticationAllowed(tenant, EMAIL))
                .isInstanceOf(EmailNotVerifiedException.class);

        // The explicit pre-verified path for an administrator.
        userService.markEmailVerified(TENANT, EMAIL);
        assertThatCode(() -> enforcer.checkAuthenticationAllowed(tenant, EMAIL))
                .doesNotThrowAnyException();
    }
}

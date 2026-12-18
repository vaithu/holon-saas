package com.holonplatform.multitenant.users.config;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantUserRoleResolver;
import com.holonplatform.multitenant.permissions.SystemPermissionContext;
import com.holonplatform.multitenant.users.EmailNotVerifiedException;
import com.holonplatform.multitenant.users.EmailVerificationEnforcer;
import com.holonplatform.multitenant.users.EmailVerificationService;
import com.holonplatform.multitenant.users.TenantRole;
import com.holonplatform.multitenant.users.TenantUser;
import com.holonplatform.multitenant.users.TenantUserService;
import com.holonplatform.multitenant.users.internal.DatabaseTenantUserService;
import com.holonplatform.multitenant.users.internal.DefaultEmailVerificationService;
import com.holonplatform.multitenant.users.internal.EmailVerificationTokenDatastoreHelper;
import com.holonplatform.multitenant.users.internal.LoginFailureLockoutListener;
import com.holonplatform.multitenant.users.internal.TenantUserDatastoreHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;

import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Integration tests for {@link TenantUserAutoConfiguration}.
 *
 * <p>A mocked {@link TenantUserDatastoreHelper} stands in for a real Holon Datastore
 * so the context can be exercised without a database.
 */
class TenantUserAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TenantUserAutoConfiguration.class))
            .withUserConfiguration(DatastoreHelperConfig.class);

    /** The service under test is tenant-scoped, so the tenant it acts on must be bound. */
    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    // ── Default bean registration ─────────────────────────────────────────────

    @Test
    @DisplayName("auto-config registers DatabaseTenantUserService when no custom bean present")
    void autoConfig_registersDefaultUserService() {
        contextRunner.run(ctx -> {
            assertThat(ctx).hasSingleBean(TenantUserService.class);
            assertThat(ctx.getBean(TenantUserService.class))
                    .isInstanceOf(DatabaseTenantUserService.class);
        });
    }

    // ── Back-off when custom bean present ─────────────────────────────────────

    @Test
    @DisplayName("auto-config backs off when a custom TenantUserService bean is declared")
    void autoConfig_backsOff_whenCustomUserServicePresent() {
        contextRunner
                .withUserConfiguration(CustomUserServiceConfig.class)
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(TenantUserService.class);
                    assertThat(ctx.getBean(TenantUserService.class))
                            .isInstanceOf(CustomUserServiceConfig.CustomUserService.class);
                });
    }

    // ── Only one bean registered ──────────────────────────────────────────────

    @Test
    @DisplayName("auto-config registers exactly one TenantUserService bean")
    void autoConfig_registersSingleBean() {
        contextRunner.run(ctx ->
                assertThat(ctx.getBeansOfType(TenantUserService.class)).hasSize(1));
    }

    // ── Registered service is functional ─────────────────────────────────────

    @Test
    @DisplayName("auto-configured service can invite and retrieve users")
    void autoConfig_service_isFunctional() {
        contextRunner.run(ctx -> {
            TenantContext.set(TenantDetails.builder("acme").build());
            TenantUserService service = ctx.getBean(TenantUserService.class);
            service.invite("acme", "u1", "user@example.com", TenantRole.MEMBER);
            assertThat(service.findById("acme", "u1")).isPresent();
        });
    }

    // ── Identity services / lockout configuration ─────────────────────────────

    @Test
    @DisplayName("auto-config registers EmailVerificationService and LoginFailureLockoutListener")
    void autoConfig_registersEmailVerificationAndLockoutListener() {
        contextRunner.run(ctx -> {
            assertThat(ctx).hasSingleBean(EmailVerificationService.class);
            assertThat(ctx.getBean(EmailVerificationService.class))
                    .isInstanceOf(DefaultEmailVerificationService.class);
            assertThat(ctx).hasSingleBean(LoginFailureLockoutListener.class);
        });
    }

    @Test
    @DisplayName("lockout properties have the documented defaults")
    void lockoutProperties_defaults() {
        contextRunner.run(ctx -> {
            TenantUserLockoutProperties props = ctx.getBean(TenantUserLockoutProperties.class);
            assertThat(props.getMaxAttempts()).isEqualTo(5);
            assertThat(props.getDuration()).isEqualTo(java.time.Duration.ofMinutes(15));
        });
    }

    @Test
    @DisplayName("lockout properties bind holon.tenant.users.lockout.*")
    void lockoutProperties_bindOverrides() {
        contextRunner
                .withPropertyValues(
                        "holon.tenant.users.lockout.max-attempts=2",
                        "holon.tenant.users.lockout.duration=30m")
                .run(ctx -> {
                    TenantUserLockoutProperties props = ctx.getBean(TenantUserLockoutProperties.class);
                    assertThat(props.getMaxAttempts()).isEqualTo(2);
                    assertThat(props.getDuration()).isEqualTo(java.time.Duration.ofMinutes(30));
                });
    }

    @Test
    @DisplayName("configured max-attempts is applied to the auto-configured TenantUserService")
    void lockoutProperties_areAppliedToService() {
        contextRunner
                .withPropertyValues("holon.tenant.users.lockout.max-attempts=2")
                .run(ctx -> {
                    TenantContext.set(TenantDetails.builder("acme").build());
                    TenantUserService service = ctx.getBean(TenantUserService.class);
                    service.invite("acme", "u1", "user@example.com", TenantRole.MEMBER);

                    service.recordFailedLogin("acme", "user@example.com");
                    assertThat(service.isLocked("acme", "user@example.com")).isFalse();

                    service.recordFailedLogin("acme", "user@example.com");
                    assertThat(service.isLocked("acme", "user@example.com")).isTrue();
                });
    }

    // ── Email-verification enforcement ───────────────────────────────────────

    @Test
    @DisplayName("email-verification enforcement is required by default")
    void emailVerificationProperties_defaultsToRequired() {
        contextRunner.run(ctx -> {
            TenantEmailVerificationProperties props = ctx.getBean(TenantEmailVerificationProperties.class);
            assertThat(props.isRequired()).isTrue();
            assertThat(ctx).hasSingleBean(EmailVerificationEnforcer.class);
            assertThat(ctx.getBean(EmailVerificationEnforcer.class).isRequired()).isTrue();
        });
    }

    @Test
    @DisplayName("holon.tenant.users.email-verification.required=false opts out")
    void emailVerificationProperties_bindOptOut() {
        contextRunner
                .withPropertyValues("holon.tenant.users.email-verification.required=false")
                .run(ctx -> {
                    assertThat(ctx.getBean(TenantEmailVerificationProperties.class).isRequired()).isFalse();
                    assertThat(ctx.getBean(EmailVerificationEnforcer.class).isRequired()).isFalse();
                });
    }

    @Test
    @DisplayName("the auto-configured enforcer refuses an unverified user by default")
    void emailVerificationEnforcer_refusesUnverifiedUserByDefault() {
        contextRunner.run(ctx -> {
            TenantDetails tenant = TenantDetails.builder("acme").build();
            TenantContext.set(tenant);
            TenantUserService service = ctx.getBean(TenantUserService.class);
            service.invite("acme", "u1", "user@example.com", TenantRole.MEMBER);

            assertThatThrownBy(() -> ctx.getBean(EmailVerificationEnforcer.class)
                    .checkAuthenticationAllowed(tenant, "user@example.com"))
                    .isInstanceOf(EmailNotVerifiedException.class);
        });
    }

    @Test
    @DisplayName("the auto-configured enforcer allows an unverified user when opted out")
    void emailVerificationEnforcer_allowsUnverifiedWhenOptedOut() {
        contextRunner
                .withPropertyValues("holon.tenant.users.email-verification.required=false")
                .run(ctx -> {
                    TenantDetails tenant = TenantDetails.builder("acme").build();
                    TenantContext.set(tenant);
                    TenantUserService service = ctx.getBean(TenantUserService.class);
                    service.invite("acme", "u1", "user@example.com", TenantRole.MEMBER);

                    assertThatCode(() -> ctx.getBean(EmailVerificationEnforcer.class)
                            .checkAuthenticationAllowed(tenant, "user@example.com"))
                            .doesNotThrowAnyException();
                });
    }

    @Test
    @DisplayName("the auto-configured role resolver refuses unverified ACTIVE users by default")
    void roleResolver_refusesUnverifiedUserByDefault() {
        contextRunner.run(ctx -> {
            TenantContext.set(TenantDetails.builder("acme").build());
            TenantUserService service = ctx.getBean(TenantUserService.class);
            service.invite("acme", "u1", "user@example.com", TenantRole.MEMBER);
            SystemPermissionContext.callAsSystem(() -> service.activate("acme", "u1"));

            TenantUserRoleResolver resolver = ctx.getBean(TenantUserRoleResolver.class);
            assertThat(resolver.resolve("acme", "user@example.com")).isEmpty();
        });
    }

    @Test
    @DisplayName("the auto-configured role resolver resolves unverified ACTIVE users when opted out")
    void roleResolver_allowsUnverifiedUserWhenOptedOut() {
        contextRunner
                .withPropertyValues("holon.tenant.users.email-verification.required=false")
                .run(ctx -> {
                    TenantContext.set(TenantDetails.builder("acme").build());
                    TenantUserService service = ctx.getBean(TenantUserService.class);
                    service.invite("acme", "u1", "user@example.com", TenantRole.MEMBER);
                    SystemPermissionContext.callAsSystem(() -> service.activate("acme", "u1"));

                    TenantUserRoleResolver resolver = ctx.getBean(TenantUserRoleResolver.class);
                    assertThat(resolver.resolve("acme", "user@example.com")).isPresent();
                });
    }

    // ── Support ───────────────────────────────────────────────────────────────

    /**
     * Stands in for the real {@code @Component}-scanned {@link TenantUserDatastoreHelper}
     * (which normally requires a Holon {@code Datastore} bean) with an in-memory-backed
     * mock, so the auto-configuration can be exercised without a real database.
     */
    static class DatastoreHelperConfig {

        @Bean
        TenantUserDatastoreHelper tenantUserDatastoreHelper() {
            TenantUserDatastoreHelper helper = mock(TenantUserDatastoreHelper.class);
            java.util.Map<String, TenantUser> store = new java.util.concurrent.ConcurrentHashMap<>();

            when(helper.save(any(TenantUser.class))).thenAnswer(inv -> {
                TenantUser user = inv.getArgument(0);
                store.put(user.getTenantId() + "::" + user.getUserId(), user);
                return user;
            });
            when(helper.findById(anyString(), anyString())).thenAnswer(inv ->
                    Optional.ofNullable(store.get(inv.getArgument(1) + "::" + inv.getArgument(0))));
            when(helper.findByTenantIdAndEmailIgnoreCase(anyString(), anyString())).thenAnswer(inv -> {
                String tenantId = inv.getArgument(0);
                String email = inv.getArgument(1);
                return store.values().stream()
                        .filter(u -> u.getTenantId().equals(tenantId) && u.getEmail().equals(email))
                        .findFirst();
            });
            return helper;
        }

        @Bean
        EmailVerificationTokenDatastoreHelper emailVerificationTokenDatastoreHelper() {
            return mock(EmailVerificationTokenDatastoreHelper.class);
        }
    }

    static class CustomUserServiceConfig {

        @Bean
        TenantUserService tenantUserService() {
            return new CustomUserService();
        }

        static class CustomUserService implements TenantUserService {
            @Override
            public TenantUser invite(String tenantId, String userId, String email, TenantRole role) {
                return TenantUser.builder(userId, tenantId, email).role(role).build();
            }

            @Override
            public TenantUser acceptInvitation(String tenantId, String userId, String email, TenantRole role,
                    java.util.Map<String, String> attributes) {
                return TenantUser.builder(userId, tenantId, email).role(role).build();
            }

            @Override
            public TenantUser activate(String tenantId, String userId) {
                return null;
            }

            @Override
            public TenantUser suspend(String tenantId, String userId) {
                return null;
            }

            @Override
            public void remove(String tenantId, String userId) {
            }

            @Override
            public TenantUser changeRole(String tenantId, String userId, TenantRole newRole) {
                return null;
            }

            @Override
            public void recordLogin(String tenantId, String userId) {
            }

            @Override
            public Optional<TenantUser> findById(String tenantId, String userId) {
                return Optional.empty();
            }

            @Override
            public Optional<TenantUser> findByEmail(String tenantId, String email) {
                return Optional.empty();
            }

            @Override
            public java.util.List<TenantUser> findByTenant(String tenantId, int offset, int limit) {
                return java.util.List.of();
            }

            @Override
            public java.util.List<TenantUser> findByRole(String tenantId, TenantRole role, int offset, int limit) {
                return java.util.List.of();
            }

            @Override
            public java.util.List<TenantUser> findByStatus(String tenantId,
                    com.holonplatform.multitenant.users.TenantUserStatus status, int offset, int limit) {
                return java.util.List.of();
            }

            @Override
            public long count(String tenantId) {
                return 0;
            }

            @Override
            public long countByStatus(String tenantId, com.holonplatform.multitenant.users.TenantUserStatus status) {
                return 0;
            }

            @Override
            public void deleteAll(String tenantId) {
            }
        }
    }
}

package com.holonplatform.multitenant.signup.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.data.DatabaseDialect;
import com.holonplatform.multitenant.data.SchemaInitSqlProvider;
import com.holonplatform.multitenant.data.SchemaNameResolver;
import com.holonplatform.multitenant.data.TenantDataSourceRegistry;
import com.holonplatform.multitenant.data.TenantSchemaStrategy;
import com.holonplatform.multitenant.data.datasource.BoundedTenantDataSourceRegistry;
import com.holonplatform.multitenant.data.datasource.SchemaPerTenantDataSourceProvider;
import com.holonplatform.multitenant.data.datasource.TenantAwareDataSource;
import com.holonplatform.multitenant.data.migration.TenantSchemaInitializer;
import com.holonplatform.multitenant.onboarding.TenantRepository;
import com.holonplatform.multitenant.onboarding.internal.DefaultTenantOnboardingService;
import com.holonplatform.multitenant.permissions.SystemPermissionContext;
import com.holonplatform.multitenant.permissions.TenantPermissionService;
import com.holonplatform.multitenant.permissions.exception.PermissionDeniedException;
import com.holonplatform.multitenant.permissions.internal.PermissionAspect;
import com.holonplatform.multitenant.signup.AccountCredentialsStore;
import com.holonplatform.multitenant.signup.SignupException;
import com.holonplatform.multitenant.signup.SignupRequest;
import com.holonplatform.multitenant.users.TenantRole;
import com.holonplatform.multitenant.users.TenantUser;
import com.holonplatform.multitenant.users.TenantUserService;
import com.holonplatform.multitenant.users.TenantUserStatus;
import com.holonplatform.multitenant.users.internal.TenantUserDatastoreHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * Regression test for the signup resume guard, exercised against the <strong>real</strong>
 * {@link PermissionAspect} wired into a Spring context (not a mocked {@code TenantUserService}).
 *
 * <h2>Two defects this test guards against</h2>
 * <ol>
 *   <li><b>Workspace takeover (P0)</b>: the guard only blocked resuming a workspace when an
 *       {@code ACTIVE} OWNER existed, so a workspace whose only owner was {@code SUSPENDED}
 *       still resumed and the anonymous signup caller became OWNER with no proof of ownership.
 *       The guard must now block on <em>any</em> OWNER membership that is not REMOVED.</li>
 *   <li><b>Wrong exception type</b>: the guard called {@code tenantUserService.findByRole(...)},
 *       which is {@code @RequiresPermission}-guarded. Because signup is anonymous, the real
 *       aspect denied the call and a workspace collision surfaced as
 *       {@code PermissionDeniedException} (HTTP 500) instead of {@link SignupException}
 *       "workspace already exists". The guard now runs in
 *       {@link SystemPermissionContext}, which the aspect explicitly honours.</li>
 * </ol>
 */
class DefaultSignupServiceOwnerGuardTest {

    @AfterEach
    void clearTenantContext() {
        TenantContext.clear();
    }

    @Test
    void existingWorkspaceWithActiveOwner_throwsSignupException_notPermissionDenied() {
        String tenantId = "acme-" + UUID.randomUUID().toString().substring(0, 8);
        String email = "owner@owner.test";

        withRealSignupStack(harness -> {
            TenantDetails tenant = harness.onboard(tenantId);
            harness.seedUser(tenant, "owner-1", email, TenantRole.OWNER, TenantUserStatus.ACTIVE);

            // Sanity check: the aspect is genuinely enforcing @RequiresPermission on the
            // anonymous path — an unguarded findByRole call is denied.
            assertThatThrownBy(() -> harness.tenantUserService.findByRole(
                    tenantId, TenantRole.OWNER, 0, 10))
                    .isInstanceOf(PermissionDeniedException.class);

            SignupRequest request = SignupRequest.builder(tenantId, "attacker@evil.test", "s3cr3t!9")
                    .companyName("Acme Inc.")
                    .plan(TenantPlan.STARTER)
                    .build();

            assertThatThrownBy(() -> harness.signupService.signup(request))
                    .isInstanceOf(SignupException.class)
                    .hasMessageContaining("already exists");
            assertThat(harness.credentialsStore.lastTenantId).isNull();
        });
    }

    @Test
    void existingWorkspaceWithOnlySuspendedOwner_throwsSignupException() {
        String tenantId = "acme-" + UUID.randomUUID().toString().substring(0, 8);
        String email = "owner@suspended.test";

        withRealSignupStack(harness -> {
            TenantDetails tenant = harness.onboard(tenantId);
            harness.seedUser(tenant, "owner-1", email, TenantRole.OWNER, TenantUserStatus.SUSPENDED);

            SignupRequest request = SignupRequest.builder(tenantId, "attacker@evil.test", "s3cr3t!9")
                    .companyName("Acme Inc.")
                    .plan(TenantPlan.STARTER)
                    .build();

            // A suspended owner still owns the workspace; resuming would let the caller become
            // OWNER of a workspace they have no proof of ownership over.
            assertThatThrownBy(() -> harness.signupService.signup(request))
                    .isInstanceOf(SignupException.class)
                    .hasMessageContaining("already exists");
            assertThat(harness.credentialsStore.lastTenantId).isNull();
        });
    }

    @Test
    void existingWorkspaceWithOnlyRemovedOwners_resumeIsAllowed_andNoPermissionDenied() {
        String tenantId = "acme-" + UUID.randomUUID().toString().substring(0, 8);
        String newOwnerEmail = "new-owner@resume.test";

        withRealSignupStack(harness -> {
            TenantDetails tenant = harness.onboard(tenantId);
            // A REMOVED owner is the historical row left behind by a previous owner; it does not
            // own the workspace any more, so the partially-failed signup may be resumed.
            harness.seedUser(tenant, "owner-old", "old@removed.test",
                    TenantRole.OWNER, TenantUserStatus.REMOVED);

            SignupRequest request = SignupRequest.builder(tenantId, newOwnerEmail, "s3cr3t!9")
                    .companyName("Acme Inc.")
                    .plan(TenantPlan.STARTER)
                    .build();

            TenantDetails result = harness.signupService.signup(request);
            assertThat(result.tenantId()).isEqualTo(tenantId);

            // The new owner was created as ACTIVE in the tenant's own schema (the REMOVED row is
            // filtered out by findByTenant), and credentials were stored for the new owner.
            assertThat(TenantContextTemplate.call(result,
                    () -> SystemPermissionContext.callAsSystem(
                            () -> harness.tenantUserService.findByTenant(tenantId, 0, 10))))
                    .hasSize(1)
                    .first()
                    .satisfies(user -> {
                        assertThat(user.getEmail()).isEqualTo(newOwnerEmail);
                        assertThat(user.getStatus()).isEqualTo(TenantUserStatus.ACTIVE);
                        assertThat(user.getRole()).isEqualTo(TenantRole.OWNER);
                    });
            assertThat(harness.credentialsStore.lastTenantId).isEqualTo(tenantId);
            assertThat(harness.credentialsStore.lastEmail).isEqualTo(newOwnerEmail);
        });
    }

    // -------------------------------------------------------------------------
    // Harness
    // -------------------------------------------------------------------------

    private static final class Harness {
        final DefaultSignupService signupService;
        final DefaultTenantOnboardingService onboardingService;
        final TenantRepository tenantRepository;
        final TenantUserService tenantUserService;
        final InMemoryAccountCredentialsStore credentialsStore;
        final TenantUserDatastoreHelper datastoreHelper;
        final PlatformTransactionManager txManager;

        Harness(DefaultSignupService signupService,
                DefaultTenantOnboardingService onboardingService, TenantRepository tenantRepository,
                TenantUserService tenantUserService, InMemoryAccountCredentialsStore credentialsStore,
                TenantUserDatastoreHelper datastoreHelper, PlatformTransactionManager txManager) {
            this.signupService = signupService;
            this.onboardingService = onboardingService;
            this.tenantRepository = tenantRepository;
            this.tenantUserService = tenantUserService;
            this.credentialsStore = credentialsStore;
            this.datastoreHelper = datastoreHelper;
            this.txManager = txManager;
        }

        /**
         * Seeds a membership directly through the Datastore helper, so the test can create the
         * exact pre-existing ownership states (ACTIVE / SUSPENDED / REMOVED owner) the resume
         * guard must reason about without going through the permission-gated service API.
         */
        void seedUser(TenantDetails tenant, String userId, String email, TenantRole role,
                TenantUserStatus status) {
            TenantContextTemplate.run(tenant, () ->
                    new TransactionTemplate(txManager).executeWithoutResult(tx ->
                            datastoreHelper.save(TenantUser.builder(userId, tenant.tenantId(), email)
                                    .role(role)
                                    .status(status)
                                    .build())));
        }

        TenantDetails onboard(String tenantId) {
            return onboardingService.onboard(
                    com.holonplatform.multitenant.onboarding.TenantOnboardingRequest.builder(tenantId)
                            .name("Acme Inc.")
                            .plan(TenantPlan.STARTER)
                            .adminEmail("owner@" + tenantId + ".test")
                            .build())
                    .orThrow()
                    .tenant();
        }
    }

    private static void withRealSignupStack(java.util.function.Consumer<Harness> testBody) {
        String jdbcUrl = "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";

        SchemaNameResolver schemaNameResolver = SchemaNameResolver.withPrefix("tenant_");
        SchemaInitSqlProvider initSqlProvider = SchemaInitSqlProvider.forDialect(DatabaseDialect.H2);
        SchemaPerTenantDataSourceProvider provider = new SchemaPerTenantDataSourceProvider(
                jdbcUrl, "sa", "", schemaNameResolver, initSqlProvider);

        try (TenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(provider, 10)) {
            TenantAwareDataSource dataSource =
                    new TenantAwareDataSource(TenantSchemaStrategy.SCHEMA_PER_TENANT, registry);
            dataSource.setStartupPhase(true);

            TenantSchemaInitializer schemaInitializer = new TenantSchemaInitializer(registry, schemaNameResolver);
            schemaInitializer.setDialect(DatabaseDialect.H2);
            schemaInitializer.setAutoCreateSchema(true);

            TenantRepository tenantRepository = new InMemoryTenantRepository();
            ApplicationEventPublisher noopPublisher = event -> { };
            DefaultTenantOnboardingService onboardingService =
                    new DefaultTenantOnboardingService(tenantRepository, schemaInitializer, noopPublisher);

            InMemoryAccountCredentialsStore credentialsStore = new InMemoryAccountCredentialsStore();
            PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

            new ApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(
                            com.holonplatform.jpa.spring.boot.JpaAutoConfiguration.class,
                            com.holonplatform.jpa.spring.boot.JpaDatastoreAutoConfiguration.class,
                            org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration.class,
                            org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration.class,
                            org.springframework.boot.autoconfigure.aop.AopAutoConfiguration.class,
                            com.holonplatform.multitenant.config.TenantCoreAutoConfiguration.class,
                            com.holonplatform.multitenant.users.config.TenantUserAutoConfiguration.class))
                    .withUserConfiguration(EntityScanConfig.class, PermissionsConfig.class)
                    .withBean(TenantAwareDataSource.class, () -> dataSource)
                    .withPropertyValues(
                            "spring.jpa.hibernate.ddl-auto=none",
                            "spring.jpa.open-in-view=false",
                            "spring.jpa.properties.jakarta.persistence.validation.mode=none",
                            "spring.jpa.properties.hibernate.integration.beanvalidation=false")
                    .run(ctx -> {
                        assertThat(ctx).hasNotFailed();
                        assertThat(ctx).hasSingleBean(PermissionAspect.class);

                        TenantUserService tenantUserService = ctx.getBean(TenantUserService.class);
                        DefaultSignupService signupService = new DefaultSignupService(
                                onboardingService, tenantRepository, tenantUserService, credentialsStore,
                                passwordEncoder);

                        testBody.accept(new Harness(signupService, onboardingService, tenantRepository,
                                tenantUserService, credentialsStore,
                                ctx.getBean(TenantUserDatastoreHelper.class),
                                ctx.getBean(PlatformTransactionManager.class)));
                    });
        }
    }

    // -------------------------------------------------------------------------
    // Support
    // -------------------------------------------------------------------------

    @org.springframework.boot.persistence.autoconfigure.EntityScan("com.holonplatform.multitenant.users")
    static class EntityScanConfig {
    }

    /**
     * Wires the real {@link PermissionAspect} with a permission service that grants nothing —
     * exactly what an anonymous signup request looks like to the aspect (no authenticated
     * principal, so no permission is held).
     */
    @Configuration
    @EnableAspectJAutoProxy
    static class PermissionsConfig {

        @Bean
        PermissionAspect permissionAspect() {
            TenantPermissionService denyingPermissions = mock(TenantPermissionService.class);
            return new PermissionAspect(denyingPermissions);
        }
    }

    static class InMemoryTenantRepository implements TenantRepository {
        private final Map<String, TenantDetails> store = new ConcurrentHashMap<>();

        @Override
        public TenantDetails save(TenantDetails tenant) {
            store.put(tenant.tenantId(), tenant);
            return tenant;
        }

        @Override
        public Optional<TenantDetails> findById(String tenantId) {
            return Optional.ofNullable(store.get(tenantId));
        }

        @Override
        public boolean exists(String tenantId) {
            return store.containsKey(tenantId);
        }
    }

    static class InMemoryAccountCredentialsStore implements AccountCredentialsStore {
        final Map<String, String> savedCredentials = new HashMap<>();
        String lastTenantId;
        String lastEmail;

        @Override
        public boolean existsByEmail(String tenantId, String email) {
            return savedCredentials.containsKey(tenantId + "::" + email);
        }

        @Override
        public void save(String tenantId, String email, String encodedPassword) {
            this.lastTenantId = tenantId;
            this.lastEmail = email;
            savedCredentials.put(tenantId + "::" + email, encodedPassword);
        }
    }
}

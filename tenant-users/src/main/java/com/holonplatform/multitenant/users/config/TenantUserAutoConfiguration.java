package com.holonplatform.multitenant.users.config;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.multitenant.TenantUserRoleResolver;
import com.holonplatform.multitenant.permissions.TenantPermissionService;
import com.holonplatform.multitenant.users.EmailVerificationSender;
import com.holonplatform.multitenant.users.EmailVerificationService;
import com.holonplatform.multitenant.users.TenantUserService;
import com.holonplatform.multitenant.users.internal.DatabaseTenantUserService;
import com.holonplatform.multitenant.users.internal.DefaultEmailVerificationService;
import com.holonplatform.multitenant.users.internal.EmailVerificationTokenDatastoreHelper;
import com.holonplatform.multitenant.users.internal.LoginFailureLockoutListener;
import com.holonplatform.multitenant.users.internal.TenantUserDatastoreHelper;
import com.holonplatform.multitenant.users.internal.TenantUserServiceRoleResolver;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * Spring Boot auto-configuration for the tenant user management subsystem.
 *
 * <p>Registers a single {@link TenantUserService} bean when none is already present:
 * {@link DatabaseTenantUserService}, backed by Holon Datastore via
 * {@link TenantUserDatastoreHelper}. A {@code Datastore} bean must be configured
 * (e.g. via {@code holon-datastore-jpa}) for this module to start.
 *
 * <p>Also registers a {@link TenantUserRoleResolver} bean adapting {@link TenantUserService},
 * so other modules (e.g. {@code holon-multi-tenant-permissions}) can resolve a user's roles
 * without depending on this module's concrete types, plus the email-verification service and the
 * login-failure lockout listener.
 *
 * <h2>Configuration properties</h2>
 * <pre>
 * holon.tenant.users.lockout.max-attempts=5
 * holon.tenant.users.lockout.duration=15m
 * </pre>
 */
@AutoConfiguration
@Import(TenantUserEntityScanRegistrar.class)
@EnableConfigurationProperties(TenantUserLockoutProperties.class)
public class TenantUserAutoConfiguration {

    /**
     * Registers the {@link TenantUserDatastoreHelper} explicitly — it is not
     * {@code @Component}-scanned (it lives in an internal package outside any consuming
     * application's own base package), so this module must construct it itself.
     */
    @Bean
    @ConditionalOnMissingBean(TenantUserDatastoreHelper.class)
    public TenantUserDatastoreHelper tenantUserDatastoreHelper(Datastore datastore) {
        return new TenantUserDatastoreHelper(datastore);
    }

    @Bean
    @ConditionalOnMissingBean(TenantUserService.class)
    public TenantUserService databaseTenantUserService(TenantUserDatastoreHelper datastoreHelper,
            ObjectProvider<TenantPermissionService> permissionServiceProvider,
            ObjectProvider<ApplicationEventPublisher> eventPublisherProvider,
            TenantUserLockoutProperties lockoutProperties) {
        // Lazy provider avoids an auto-configuration ordering cycle: tenant-permissions backs off
        // until the TenantUserRoleResolver bean declared below exists.
        return new DatabaseTenantUserService(datastoreHelper, permissionServiceProvider.getIfAvailable(),
                lockoutProperties.getMaxAttempts(), lockoutProperties.getDuration(),
                eventPublisherProvider.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean(TenantUserRoleResolver.class)
    public TenantUserRoleResolver tenantUserServiceRoleResolver(TenantUserDatastoreHelper datastoreHelper) {
        return new TenantUserServiceRoleResolver(datastoreHelper);
    }

    @Bean
    @ConditionalOnMissingBean(EmailVerificationTokenDatastoreHelper.class)
    public EmailVerificationTokenDatastoreHelper emailVerificationTokenDatastoreHelper(Datastore datastore) {
        return new EmailVerificationTokenDatastoreHelper(datastore);
    }

    @Bean
    @ConditionalOnMissingBean(EmailVerificationService.class)
    public EmailVerificationService emailVerificationService(
            EmailVerificationTokenDatastoreHelper tokenHelper,
            TenantUserDatastoreHelper userHelper,
            TenantUserService userService,
            ObjectProvider<EmailVerificationSender> senderProvider) {
        return new DefaultEmailVerificationService(tokenHelper, userHelper, userService,
                senderProvider.getIfAvailable(), DefaultEmailVerificationService.DEFAULT_TOKEN_TTL);
    }

    @Bean
    @ConditionalOnMissingBean(LoginFailureLockoutListener.class)
    public LoginFailureLockoutListener loginFailureLockoutListener(TenantUserService userService) {
        return new LoginFailureLockoutListener(userService);
    }
}

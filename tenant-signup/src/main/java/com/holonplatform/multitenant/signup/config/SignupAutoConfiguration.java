package com.holonplatform.multitenant.signup.config;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.multitenant.onboarding.TenantOnboardingService;
import com.holonplatform.multitenant.onboarding.TenantRepository;
import com.holonplatform.multitenant.signup.AccountCredentialsStore;
import com.holonplatform.multitenant.signup.SignupService;
import com.holonplatform.multitenant.signup.internal.DefaultPasswordResetService;
import com.holonplatform.multitenant.signup.internal.DefaultSignupService;
import com.holonplatform.multitenant.signup.internal.PasswordResetTokenStore;
import com.holonplatform.multitenant.signup.password.PasswordResetSender;
import com.holonplatform.multitenant.signup.password.PasswordResetService;
import com.holonplatform.multitenant.users.TenantUserService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Spring Boot auto-configuration for the reusable self-service sign-up flow.
 *
 * <p>Registers a {@link SignupService} bean automatically as soon as the
 * implementing application provides:
 * <ul>
 *   <li>an {@link AccountCredentialsStore} bean — the only piece of application-specific
 *       code required (typically a ~15-line adapter around the app's own login table)</li>
 *   <li>a {@link PasswordEncoder} bean — normally already required for Spring Security</li>
 * </ul>
 * No other wiring is necessary: {@link TenantOnboardingService}, {@link TenantRepository}
 * and {@link TenantUserService} are supplied by their own auto-configurations.
 */
@AutoConfiguration
@ConditionalOnBean({AccountCredentialsStore.class, PasswordEncoder.class})
@Import(SignupEntityScanRegistrar.class)
public class SignupAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(SignupService.class)
    public SignupService signupService(TenantOnboardingService onboardingService,
                                        TenantRepository tenantRepository,
                                        TenantUserService tenantUserService,
                                        AccountCredentialsStore credentialsStore,
                                        PasswordEncoder passwordEncoder) {
        return new DefaultSignupService(onboardingService, tenantRepository, tenantUserService,
                credentialsStore, passwordEncoder);
    }

    /**
     * Registers the tenant-aware token store for password resets when none is present.
     */
    @Bean
    @ConditionalOnMissingBean(PasswordResetTokenStore.class)
    public PasswordResetTokenStore passwordResetTokenStore(Datastore datastore) {
        return new PasswordResetTokenStore(datastore);
    }

    /**
     * Registers the default {@link PasswordResetService} when the application provides
     * credentials storage, a {@link PasswordEncoder} and a Holon {@code Datastore}. A
     * {@link PasswordResetSender} bean is optional; without one the raw token is only returned to
     * the caller.
     */
    @Bean
    @ConditionalOnMissingBean(PasswordResetService.class)
    public PasswordResetService passwordResetService(PasswordResetTokenStore tokenStore,
                                                     AccountCredentialsStore credentialsStore,
                                                     PasswordEncoder passwordEncoder,
                                                     ObjectProvider<PasswordResetSender> senderProvider,
                                                     ObjectProvider<ApplicationEventPublisher> eventPublisherProvider) {
        return new DefaultPasswordResetService(tokenStore, credentialsStore, passwordEncoder,
                senderProvider.getIfAvailable(), DefaultPasswordResetService.DEFAULT_TOKEN_TTL,
                eventPublisherProvider.getIfAvailable());
    }
}


package com.holonplatform.multitenant.signup.config;

import com.holonplatform.multitenant.onboarding.TenantOnboardingService;
import com.holonplatform.multitenant.onboarding.TenantRepository;
import com.holonplatform.multitenant.signup.AccountCredentialsStore;
import com.holonplatform.multitenant.signup.SignupService;
import com.holonplatform.multitenant.signup.internal.DefaultPasswordResetService;
import com.holonplatform.multitenant.signup.internal.DefaultSignupService;
import com.holonplatform.multitenant.signup.internal.PasswordResetTokenStore;
import com.holonplatform.multitenant.signup.password.PasswordResetService;
import com.holonplatform.multitenant.users.TenantUserService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class SignupAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(SignupAutoConfiguration.class))
            .withUserConfiguration(SupportConfig.class);

    @Test
    @DisplayName("registers SignupService and PasswordResetService when prerequisites are present")
    void registersBothServices() {
        contextRunner.run(ctx -> {
            assertThat(ctx).hasSingleBean(SignupService.class);
            assertThat(ctx.getBean(SignupService.class)).isInstanceOf(DefaultSignupService.class);
            assertThat(ctx).hasSingleBean(PasswordResetService.class);
            assertThat(ctx.getBean(PasswordResetService.class))
                    .isInstanceOf(DefaultPasswordResetService.class);
        });
    }

    @Test
    @DisplayName("backs off when the application declares its own PasswordResetService")
    void backsOffForCustomPasswordResetService() {
        contextRunner
                .withUserConfiguration(CustomResetServiceConfig.class)
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(PasswordResetService.class);
                    assertThat(ctx.getBean(PasswordResetService.class))
                            .isInstanceOf(CustomResetServiceConfig.CustomResetService.class);
                });
    }

    static class SupportConfig {

        @Bean
        TenantOnboardingService tenantOnboardingService() {
            return mock(TenantOnboardingService.class);
        }

        @Bean
        TenantRepository tenantRepository() {
            return mock(TenantRepository.class);
        }

        @Bean
        TenantUserService tenantUserService() {
            return mock(TenantUserService.class);
        }

        @Bean
        AccountCredentialsStore accountCredentialsStore() {
            return mock(AccountCredentialsStore.class);
        }

        @Bean
        PasswordEncoder passwordEncoder() {
            return mock(PasswordEncoder.class);
        }

        @Bean
        PasswordResetTokenStore passwordResetTokenStore() {
            return mock(PasswordResetTokenStore.class);
        }
    }

    static class CustomResetServiceConfig {

        @Bean
        PasswordResetService passwordResetService() {
            return new CustomResetService();
        }

        static class CustomResetService implements PasswordResetService {
            @Override
            public String requestReset(String tenantId, String email) {
                return "raw";
            }

            @Override
            public void confirmReset(String tenantId, String rawToken, String newRawPassword) {
            }

            @Override
            public void changePassword(String tenantId, String email,
                    String currentRawPassword, String newRawPassword) {
            }
        }
    }
}

package com.holonplatform.multitenant.mail.config;

import com.holonplatform.mail.provider.MailProvider;
import com.holonplatform.multitenant.admin.service.TenantAdminService;
import com.holonplatform.multitenant.mail.TenantMailAccountResolver;
import com.holonplatform.multitenant.mail.TenantMailLock;
import com.holonplatform.multitenant.mail.TenantMailProviderFactory;
import com.holonplatform.multitenant.mail.TenantMailSelector;
import com.holonplatform.multitenant.mail.TenantMailService;
import com.holonplatform.multitenant.mail.internal.ActiveTenantMailSelector;
import com.holonplatform.multitenant.mail.internal.JdbcTenantMailLock;
import com.holonplatform.multitenant.mail.internal.SharedTenantMailAccountResolver;
import com.holonplatform.multitenant.mail.internal.TenantMailPoller;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

import javax.sql.DataSource;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Tests for {@link TenantMailAutoConfiguration}.
 *
 * <p>This module is opt-in twice over: a property must be set <em>and</em> the application must
 * supply a {@link TenantMailProviderFactory}. Both halves are asserted here, along with the
 * conditions on the lock, which is the one piece whose absence is not obvious at runtime — an
 * unlocked deployment polls happily on one node and double-processes on several.
 */
class TenantMailAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TenantMailAutoConfiguration.class));

    // ── Activation ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("stays off by default, even with a provider factory present")
    void offByDefault() {
        contextRunner
                .withUserConfiguration(ProviderFactoryConfig.class)
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx).doesNotHaveBean(TenantMailService.class);
                    assertThat(ctx).doesNotHaveBean(TenantMailPoller.class);
                });
    }

    @Test
    @DisplayName("stays off when enabled but no TenantMailProviderFactory is supplied")
    void offWithoutProviderFactory() {
        contextRunner
                .withPropertyValues("holon.tenant.mail.enabled=true")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx).doesNotHaveBean(TenantMailService.class);
                });
    }

    @Test
    @DisplayName("activates when both the property and the provider factory are present")
    void activatesWhenFullyConfigured() {
        enabledRunner().run(ctx -> {
            assertThat(ctx).hasSingleBean(TenantMailService.class);
            assertThat(ctx).hasSingleBean(TenantMailAccountResolver.class);
            assertThat(ctx).hasSingleBean(TenantMailPoller.class);
        });
    }

    @Test
    @DisplayName("keeps the service for manual polling when scheduling is disabled")
    void dropsPoller_whenSchedulingDisabled() {
        enabledRunner()
                .withPropertyValues("holon.tenant.mail.scheduling-enabled=false")
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(TenantMailService.class);
                    assertThat(ctx).doesNotHaveBean(TenantMailPoller.class);
                });
    }

    // ── Account resolver ──────────────────────────────────────────────────────

    @Test
    @DisplayName("defaults to the shared-mailbox resolver")
    void defaultsToSharedResolver() {
        enabledRunner().run(ctx -> assertThat(ctx.getBean(TenantMailAccountResolver.class))
                .isInstanceOf(SharedTenantMailAccountResolver.class));
    }

    @Test
    @DisplayName("backs off the resolver when the application supplies one")
    void backsOffResolver_whenCustomDeclared() {
        enabledRunner()
                .withUserConfiguration(CustomResolverConfig.class)
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(TenantMailAccountResolver.class);
                    assertThat(ctx.getBean(TenantMailAccountResolver.class))
                            .isSameAs(CustomResolverConfig.INSTANCE);
                });
    }

    // ── Tenant selector ───────────────────────────────────────────────────────

    @Test
    @DisplayName("no selector is created without the tenant admin module")
    void noSelector_withoutTenantAdminService() {
        enabledRunner().run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).doesNotHaveBean(TenantMailSelector.class);
            // The service must still come up: it falls back to selecting nothing rather than
            // refusing to start, so manual per-tenant polling keeps working.
            assertThat(ctx).hasSingleBean(TenantMailService.class);
        });
    }

    @Test
    @DisplayName("selects active tenants when the tenant admin module is present")
    void createsSelector_withTenantAdminService() {
        enabledRunner()
                .withUserConfiguration(TenantAdminConfig.class)
                .run(ctx -> assertThat(ctx.getBean(TenantMailSelector.class))
                        .isInstanceOf(ActiveTenantMailSelector.class));
    }

    @Test
    @DisplayName("backs off the selector when the application supplies one")
    void backsOffSelector_whenCustomDeclared() {
        enabledRunner()
                .withUserConfiguration(TenantAdminConfig.class, CustomSelectorConfig.class)
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(TenantMailSelector.class);
                    assertThat(ctx.getBean(TenantMailSelector.class))
                            .isSameAs(CustomSelectorConfig.INSTANCE);
                });
    }

    // ── Cross-node lock ───────────────────────────────────────────────────────

    @Test
    @DisplayName("no lock is created unless it is explicitly enabled")
    void noLock_byDefault() {
        enabledRunner()
                .withUserConfiguration(DataSourceConfig.class)
                .run(ctx -> assertThat(ctx).doesNotHaveBean(TenantMailLock.class));
    }

    @Test
    @DisplayName("creates the JDBC lease lock when enabled and a DataSource exists")
    void createsJdbcLock_whenEnabledWithDataSource() {
        enabledRunner()
                .withUserConfiguration(DataSourceConfig.class)
                .withPropertyValues("holon.tenant.mail.lock.enabled=true")
                .run(ctx -> assertThat(ctx.getBean(TenantMailLock.class))
                        .isInstanceOf(JdbcTenantMailLock.class));
    }

    @Test
    @DisplayName("enabling the lock without a DataSource starts anyway but leaves mailboxes unprotected")
    void startsUnprotected_whenLockEnabledWithoutDataSource() {
        enabledRunner()
                .withPropertyValues("holon.tenant.mail.lock.enabled=true")
                .run(ctx -> {
                    // Deliberately not a startup failure: refusing to boot would take the whole
                    // application down over a degraded guarantee. The service logs a warning.
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx).doesNotHaveBean(TenantMailLock.class);
                    assertThat(ctx).hasSingleBean(TenantMailService.class);
                });
    }

    @Test
    @DisplayName("backs off the lock when the application supplies one")
    void backsOffLock_whenCustomDeclared() {
        enabledRunner()
                .withUserConfiguration(DataSourceConfig.class, CustomLockConfig.class)
                .withPropertyValues("holon.tenant.mail.lock.enabled=true")
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(TenantMailLock.class);
                    assertThat(ctx.getBean(TenantMailLock.class))
                            .isSameAs(CustomLockConfig.INSTANCE);
                });
    }

    @Test
    @DisplayName("rejects a lock table name that is not a plain identifier")
    void rejectsUnsafeLockTableName() {
        enabledRunner()
                .withUserConfiguration(DataSourceConfig.class)
                .withPropertyValues("holon.tenant.mail.lock.enabled=true",
                        "holon.tenant.mail.lock.table-name=lock; DROP TABLE tenants--")
                .run(ctx -> {
                    assertThat(ctx).hasFailed();
                    assertThat(ctx).getFailure()
                            .rootCause()
                            .isInstanceOf(IllegalArgumentException.class);
                });
    }

    // ── Service ───────────────────────────────────────────────────────────────

    @Test
    @DisplayName("backs off the service when the application supplies one")
    void backsOffService_whenCustomDeclared() {
        enabledRunner()
                .withUserConfiguration(CustomServiceConfig.class)
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(TenantMailService.class);
                    assertThat(ctx.getBean(TenantMailService.class))
                            .isSameAs(CustomServiceConfig.INSTANCE);
                });
    }

    @Test
    @DisplayName("binds the shared mailbox properties into the configuration")
    void bindsSharedMailboxProperties() {
        enabledRunner()
                .withPropertyValues(
                        "holon.tenant.mail.shared.account-id=shared@example.test",
                        "holon.tenant.mail.shared.credentials-location=classpath:key.json")
                .run(ctx -> {
                    final TenantMailProperties properties = ctx.getBean(TenantMailProperties.class);
                    assertThat(properties.getShared().getAccountId())
                            .isEqualTo("shared@example.test");
                    assertThat(properties.getShared().getCredentialsLocation())
                            .isEqualTo("classpath:key.json");
                });
    }

    // ── Fixtures ──────────────────────────────────────────────────────────────

    private ApplicationContextRunner enabledRunner() {
        return contextRunner
                .withUserConfiguration(ProviderFactoryConfig.class)
                .withPropertyValues("holon.tenant.mail.enabled=true");
    }

    @Configuration(proxyBeanMethods = false)
    static class ProviderFactoryConfig {
        @Bean
        TenantMailProviderFactory tenantMailProviderFactory() {
            return (tenant, account) -> mock(MailProvider.class);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class TenantAdminConfig {
        @Bean
        TenantAdminService tenantAdminService() {
            return mock(TenantAdminService.class);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class DataSourceConfig {
        @Bean
        DataSource dataSource() {
            return new EmbeddedDatabaseBuilder()
                    .setType(EmbeddedDatabaseType.H2)
                    .generateUniqueName(true)
                    .build();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomResolverConfig {
        static final TenantMailAccountResolver INSTANCE = TenantMailAccountResolver.none();

        @Bean
        TenantMailAccountResolver tenantMailAccountResolver() {
            return INSTANCE;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomSelectorConfig {
        static final TenantMailSelector INSTANCE = List::of;

        @Bean
        TenantMailSelector tenantMailSelector() {
            return INSTANCE;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomLockConfig {
        static final TenantMailLock INSTANCE = TenantMailLock.none();

        @Bean
        TenantMailLock tenantMailLock() {
            return INSTANCE;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomServiceConfig {
        static final TenantMailService INSTANCE = mock(TenantMailService.class);

        @Bean
        TenantMailService tenantMailService() {
            return INSTANCE;
        }
    }
}

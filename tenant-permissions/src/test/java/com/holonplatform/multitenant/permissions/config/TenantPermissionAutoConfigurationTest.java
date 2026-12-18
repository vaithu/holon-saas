package com.holonplatform.multitenant.permissions.config;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantUserRoleResolver;
import com.holonplatform.multitenant.cache.CacheInvalidationBroadcaster;
import com.holonplatform.multitenant.cache.CacheInvalidationPrefixEvent;
import com.holonplatform.multitenant.permissions.TenantPermissionService;
import com.holonplatform.multitenant.permissions.cache.InMemoryCacheInvalidationBroadcaster;
import com.holonplatform.multitenant.permissions.internal.PermissionAspect;
import com.holonplatform.multitenant.permissions.internal.PermissionEntity;
import com.holonplatform.multitenant.permissions.internal.TenantPermissionDatastoreHelper;
import com.holonplatform.multitenant.permissions.internal.TenantRoleManagementDatastoreHelper;
import com.holonplatform.multitenant.permissions.internal.VirtualThreadOptimizedTenantPermissionService;
import com.holonplatform.multitenant.permissions.provisioning.DefaultPermissionProvisioner;
import com.holonplatform.multitenant.permissions.view.TenantRoleManagementService;
import com.holonplatform.multitenant.permissions.view.internal.DefaultTenantRoleManagementService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Verifies {@link TenantPermissionAutoConfiguration} registers expected beans.
 *
 * <p>A mocked {@link TenantPermissionDatastoreHelper} stands in for a real Holon
 * Datastore so the context can be exercised without a database.
 */
class TenantPermissionAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TenantPermissionAutoConfiguration.class))
            .withBean(TenantUserRoleResolver.class, () -> mock(TenantUserRoleResolver.class))
            .withUserConfiguration(DatastoreHelperConfig.class);

    @Test
    @DisplayName("auto-config registers TenantPermissionService bean")
    void registersPermissionService() {
        contextRunner.run(ctx -> assertThat(ctx).hasSingleBean(TenantPermissionService.class));
    }

    @Test
    @DisplayName("auto-config registers VirtualThreadOptimizedTenantPermissionService by default")
    void registersDatabaseBackedImplementation() {
        contextRunner.run(ctx -> {
            TenantPermissionService service = ctx.getBean(TenantPermissionService.class);
            assertThat(service).isInstanceOf(VirtualThreadOptimizedTenantPermissionService.class);
        });
    }

    @Test
    @DisplayName("auto-config registers PermissionAspect bean")
    void registersPermissionAspect() {
        contextRunner.run(ctx -> assertThat(ctx).hasSingleBean(PermissionAspect.class));
    }

    @Test
    @DisplayName("custom TenantPermissionService bean overrides default")
    void customBeanOverridesDefault() {
        TenantPermissionService custom = mock(TenantPermissionService.class);

        contextRunner.withBean(TenantPermissionService.class, () -> custom)
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(TenantPermissionService.class);
                    assertThat(ctx.getBean(TenantPermissionService.class)).isSameAs(custom);
                    assertThat(ctx).doesNotHaveBean(VirtualThreadOptimizedTenantPermissionService.class);
                });
    }

    @Test
    @DisplayName("auto-config registers the onboarding permission provisioner")
    void registersDefaultPermissionProvisioner() {
        contextRunner.run(ctx ->
                assertThat(ctx).hasSingleBean(DefaultPermissionProvisioner.class));
    }

    @Test
    @DisplayName("plan-specific provisioning can be disabled by property")
    void planProvisioningCanBeDisabledByProperty() {
        contextRunner
                .withPropertyValues("holon.tenant.permissions.plan-provisioning-enabled=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(DefaultPermissionProvisioner.class));
    }

    @Test
    @DisplayName("auto-config wires the CacheInvalidationBroadcaster into the permission service")
    void permissionService_publishesToBroadcasterBean() {
        InMemoryCacheInvalidationBroadcaster broadcaster = new InMemoryCacheInvalidationBroadcaster();
        contextRunner.withBean(CacheInvalidationBroadcaster.class, () -> broadcaster)
                .run(ctx -> {
                    TenantContext.set(TenantDetails.builder("acme").build());
                    try {
                        ctx.getBean(TenantPermissionService.class).invalidateTenantCache("acme");
                    } finally {
                        TenantContext.clear();
                    }
                    assertThat(broadcaster.getPublishedPrefixEvents()).hasSize(1);
                    CacheInvalidationPrefixEvent event = broadcaster.getPublishedPrefixEvents().get(0);
                    assertThat(event.cacheName())
                            .isEqualTo(VirtualThreadOptimizedTenantPermissionService.CACHE_NAME);
                    assertThat(event.keyPrefix()).isEqualTo("acme|");
                });
    }

    @Test
    @DisplayName("auto-config wires the CacheInvalidationBroadcaster into the role management service")
    void roleManagementService_publishesToBroadcasterBean() {
        InMemoryCacheInvalidationBroadcaster broadcaster = new InMemoryCacheInvalidationBroadcaster();
        contextRunner
                .withBean(TenantRoleManagementDatastoreHelper.class,
                        () -> mock(TenantRoleManagementDatastoreHelper.class))
                .withBean(CacheInvalidationBroadcaster.class, () -> broadcaster)
                .run(ctx -> {
                    TenantContext.set(TenantDetails.builder("acme").build());
                    try {
                        ctx.getBean(TenantRoleManagementService.class)
                                .setActionOverride("acme", "SALESMAN", "customer-details", "READ", true);
                    } finally {
                        TenantContext.clear();
                    }
                    assertThat(broadcaster.getListenerCount()).isGreaterThanOrEqualTo(2);
                    assertThat(broadcaster.getPublishedPrefixEvents()).hasSize(1);
                    CacheInvalidationPrefixEvent event = broadcaster.getPublishedPrefixEvents().get(0);
                    assertThat(event.cacheName())
                            .isEqualTo(DefaultTenantRoleManagementService.CACHE_NAME);
                    assertThat(event.keyPrefix()).isEqualTo("acme:SALESMAN:");
                });
    }

    // ── Support ───────────────────────────────────────────────────────────────

    /**
     * Stands in for the real {@code @Component}-scanned {@link TenantPermissionDatastoreHelper}
     * (which normally requires a Holon {@code Datastore} bean) with an in-memory-backed
     * mock, so the auto-configuration can be exercised without a real database.
     */
    static class DatastoreHelperConfig {

        @org.springframework.context.annotation.Bean
        TenantPermissionDatastoreHelper tenantPermissionDatastoreHelper() {
            TenantPermissionDatastoreHelper helper = mock(TenantPermissionDatastoreHelper.class);
            Map<String, PermissionEntity> store = new ConcurrentHashMap<>();

            when(helper.save(any(PermissionEntity.class))).thenAnswer(inv -> {
                PermissionEntity e = inv.getArgument(0);
                store.put(e.getTenantId() + "::" + e.getRoleName() + "::" + e.getPermission(), e);
                return e;
            });
            when(helper.findByTenantIdAndRoleName(anyString(), anyString())).thenAnswer(inv -> {
                String prefix = inv.getArgument(0) + "::" + inv.getArgument(1) + "::";
                List<PermissionEntity> result = new ArrayList<>();
                store.forEach((k, v) -> { if (k.startsWith(prefix)) result.add(v); });
                return result;
            });
            when(helper.findByTenantIdAndRoleNameAndPermission(anyString(), anyString(), anyString()))
                    .thenAnswer(inv -> Optional.ofNullable(store.get(
                            inv.getArgument(0) + "::" + inv.getArgument(1) + "::" + inv.getArgument(2))));
            return helper;
        }
    }
}

package com.holonplatform.multitenant.permissions.internal;

import com.holonplatform.auth.AuthContext;
import com.holonplatform.core.Context;
import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantUserRoleResolver;
import com.holonplatform.multitenant.TenantUserRoleResolver.ResolvedTenantUserRole;
import com.holonplatform.multitenant.exception.TenantMismatchException;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;
import com.holonplatform.multitenant.permissions.view.TenantRoleManagementService;
import com.holonplatform.multitenant.permissions.view.internal.DefaultSystemDefaultPermissionRegistry;
import com.holonplatform.spring.security.SpringSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TenantPermissionServiceSecurityTest {

    private static final String TENANT = "acme";

    private final Map<String, PermissionEntity> store = new ConcurrentHashMap<>();
    private TenantPermissionDatastoreHelper helper;
    private TenantUserRoleResolver roleResolver;
    private VirtualThreadOptimizedTenantPermissionService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        store.clear();
        helper = mock(TenantPermissionDatastoreHelper.class);

        when(helper.save(any(PermissionEntity.class))).thenAnswer(inv -> {
            PermissionEntity e = inv.getArgument(0);
            store.put(key(e.getTenantId(), e.getRoleName(), e.getPermission()), e);
            return e;
        });
        when(helper.findByTenantIdAndRoleName(anyString(), anyString())).thenAnswer(inv -> {
            String tenantId = inv.getArgument(0);
            String role = inv.getArgument(1);
            return store.values().stream()
                    .filter(e -> e.getTenantId().equals(tenantId) && e.getRoleName().equals(role))
                    .toList();
        });
        when(helper.findByTenantIdAndRoleNameAndPermission(anyString(), anyString(), anyString()))
                .thenAnswer(inv -> Optional.ofNullable(
                        store.get(key(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2)))));
        when(helper.findByTenantId(anyString())).thenAnswer(inv -> {
            String tenantId = inv.getArgument(0);
            return store.values().stream().filter(e -> e.getTenantId().equals(tenantId)).toList();
        });
        when(helper.deleteByTenantIdAndRoleNameAndPermission(anyString(), anyString(), anyString()))
                .thenAnswer(inv -> store.remove(key(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2))) != null ? 1L : 0L);
        when(helper.deleteByTenantId(anyString())).thenAnswer(inv -> {
            String tenantId = inv.getArgument(0);
            List<String> keys = store.values().stream()
                    .filter(e -> e.getTenantId().equals(tenantId))
                    .map(e -> key(e.getTenantId(), e.getRoleName(), e.getPermission()))
                    .toList();
            keys.forEach(store::remove);
            return (long) keys.size();
        });

        roleResolver = mock(TenantUserRoleResolver.class);
        when(roleResolver.resolve(eq(TENANT), anyString()))
                .thenReturn(Optional.of(new ResolvedTenantUserRole(TENANT, "DRIVER", null)));

        ObjectProvider<TenantRoleManagementService> emptyProvider = mock(ObjectProvider.class);
        when(emptyProvider.getIfAvailable()).thenReturn(null);

        service = new VirtualThreadOptimizedTenantPermissionService(
                helper, roleResolver, emptyProvider, new DefaultSystemDefaultPermissionRegistry());

        Context.get().classLoaderScope().orElseThrow()
                .put(AuthContext.CONTEXT_KEY, SpringSecurity.authContext());
    }

    @AfterEach
    void tearDown() {
        Context.get().classLoaderScope().ifPresent(scope -> scope.remove(AuthContext.CONTEXT_KEY));
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    private static String key(String tenantId, String role, String permission) {
        return tenantId + "::" + role + "::" + permission;
    }

    private void authenticatingAs(String tenantId, String email) {
        TenantContext.set(TenantDetails.builder(tenantId).build());
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken(email, "n/a", "ROLE_USER"));
    }

    @Test
    @DisplayName("setPermissions replaces the full set: revoked permissions stop working")
    void setPermissions_replacesAndRevokes() {
        TenantContext.set(TenantDetails.builder(TENANT).build());

        service.setPermissions(TENANT, "DRIVER", Set.of("VIEW_OWN_TASKS", "MANAGE_DELIVERIES"));
        assertThat(service.getPermissions(TENANT, "DRIVER"))
                .containsExactlyInAnyOrder("VIEW_OWN_TASKS", "MANAGE_DELIVERIES");

        service.setPermissions(TENANT, "DRIVER", Set.of("VIEW_OWN_TASKS"));

        assertThat(service.getPermissions(TENANT, "DRIVER")).containsExactly("VIEW_OWN_TASKS");
        assertThat(service.hasPermission(TENANT, "DRIVER", "MANAGE_DELIVERIES")).isFalse();
    }

    @Test
    @DisplayName("a revoked permission no longer authorizes the current user")
    void revokedPermission_stopsAuthorizingUser() {
        authenticatingAs(TENANT, "driver@acme.com");

        service.setPermissions(TENANT, "DRIVER", Set.of("VIEW_OWN_TASKS", "MANAGE_DELIVERIES"));
        assertThat(service.currentUserHasPermission("MANAGE_DELIVERIES")).isTrue();

        service.setPermissions(TENANT, "DRIVER", Set.of("VIEW_OWN_TASKS"));
        assertThat(service.currentUserHasPermission("MANAGE_DELIVERIES")).isFalse();
        assertThat(service.currentUserHasPermission("VIEW_OWN_TASKS")).isTrue();
    }

    @Test
    @DisplayName("seedDefaultPermissions is idempotent and grants ADMIN/OWNER the wildcard")
    void seedDefaultPermissions_isIdempotent() {
        TenantContext.set(TenantDetails.builder(TENANT).build());

        service.seedDefaultPermissions(TENANT);
        int afterFirst = store.size();

        assertThat(service.getPermissions(TENANT, "ADMIN")).contains("*");
        assertThat(service.getPermissions(TENANT, "OWNER")).contains("*");
        assertThat(service.getPermissions(TENANT, "MEMBER")).contains("dashboard:READ");

        service.seedDefaultPermissions(TENANT);

        assertThat(store).hasSize(afterFirst);
    }

    @Test
    @DisplayName("tenant write methods reject a mismatched tenant id")
    void tenantMismatch_isRejected() {
        TenantContext.set(TenantDetails.builder("other").build());

        assertThatThrownBy(() -> service.setPermissions(TENANT, "DRIVER", Set.of("X")))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.grantPermissions(TENANT, "DRIVER", Set.of("X")))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.revokePermissions(TENANT, "DRIVER", Set.of("X")))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.seedDefaultPermissions(TENANT))
                .isInstanceOf(TenantMismatchException.class);
    }

    @Test
    @DisplayName("write methods carry @RequiresPermission(PERMISSION_MANAGE)")
    void writeMethods_areGuarded() throws Exception {
        for (String method : List.of("setPermissions", "grantPermissions", "revokePermissions",
                "clearPermissions", "seedDefaultPermissions")) {
            var candidates = java.util.Arrays.stream(
                            VirtualThreadOptimizedTenantPermissionService.class.getMethods())
                    .filter(m -> m.getName().equals(method))
                    .toList();
            assertThat(candidates).isNotEmpty();
            for (var m : candidates) {
                RequiresPermission ann = m.getAnnotation(RequiresPermission.class);
                assertThat(ann).as(method + " must be guarded").isNotNull();
                assertThat(ann.value()).contains("PERMISSION_MANAGE");
            }
        }
    }

    @Test
    @DisplayName("hasPermission applies the same view:ACTION bridge as currentUserHasPermission")
    void hasPermission_bridgesViewActionKeys() {
        TenantRoleManagementService roleManagementService = mock(TenantRoleManagementService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<TenantRoleManagementService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(roleManagementService);
        when(roleManagementService.isActionPermitted(TENANT, "SALESMAN", "customer-details", "CREATE"))
                .thenReturn(true);

        VirtualThreadOptimizedTenantPermissionService bridged = new VirtualThreadOptimizedTenantPermissionService(
                helper, roleResolver, provider, new DefaultSystemDefaultPermissionRegistry());

        // hasPermission(tenantId, ...) is tenant-scoped: it refuses a caller-supplied id when no
        // tenant is bound, so bind the tenant the query is about.
        TenantContext.set(TenantDetails.builder(TENANT).build());

        assertThat(bridged.hasPermission(TENANT, "SALESMAN", "customer-details:CREATE")).isTrue();
        verify(roleManagementService).isActionPermitted(TENANT, "SALESMAN", "customer-details", "CREATE");
    }
}

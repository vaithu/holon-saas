package com.holonplatform.multitenant.permissions.view.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantUserRoleResolver;
import com.holonplatform.multitenant.exception.TenantMismatchException;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;
import com.holonplatform.multitenant.permissions.internal.TenantRoleManagementDatastoreHelper;
import com.holonplatform.multitenant.permissions.view.SystemDefaultPermissionRegistry;
import com.holonplatform.multitenant.permissions.view.ViewRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class DefaultTenantRoleManagementServiceAuthorizationTest {

    private static DefaultTenantRoleManagementService service() {
        return new DefaultTenantRoleManagementService(
                mock(TenantRoleManagementDatastoreHelper.class),
                mock(ViewRegistry.class),
                mock(SystemDefaultPermissionRegistry.class),
                mock(TenantUserRoleResolver.class));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("role-management writes reject a mismatched tenant id")
    void tenantMismatch_isRejected() {
        DefaultTenantRoleManagementService service = service();
        TenantContext.set(TenantDetails.builder("other").build());

        assertThatThrownBy(() -> service.setActionOverride("acme", "SALESMAN", "view", "READ", true))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.createCustomRole("acme", "ROLE", "Role", null, null))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.deleteCustomRole("acme", "ROLE"))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.resetRoleToDefault("acme", "SALESMAN"))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.isActionPermitted("acme", "SALESMAN", "view", "READ"))
                .isInstanceOf(TenantMismatchException.class);
    }

    @Test
    @DisplayName("role-management mutators carry @RequiresPermission(ROLE_MANAGE)")
    void writeMethods_areGuarded() throws Exception {
        for (String method : List.of("createCustomRole", "deleteCustomRole", "setActionOverride",
                "resetViewToDefault", "resetRoleToDefault")) {
            var candidates = java.util.Arrays.stream(
                            DefaultTenantRoleManagementService.class.getMethods())
                    .filter(m -> m.getName().equals(method))
                    .toList();
            assertThat(candidates).as(method).isNotEmpty();
            for (var m : candidates) {
                RequiresPermission ann = m.getAnnotation(RequiresPermission.class);
                assertThat(ann).as(method + " must be guarded").isNotNull();
                assertThat(ann.value()).contains("ROLE_MANAGE");
            }
        }
    }
}

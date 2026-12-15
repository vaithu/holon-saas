package com.holonplatform.multitenant.permissions.internal;

import com.holonplatform.multitenant.permissions.SystemPermissionContext;
import com.holonplatform.multitenant.permissions.TenantPermissionService;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;
import com.holonplatform.multitenant.permissions.exception.PermissionDeniedException;
import org.aspectj.lang.JoinPoint;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class PermissionAspectSystemBypassTest {

    @RequiresPermission("PERMISSION_MANAGE")
    void guardedMethod() {
    }

    private static RequiresPermission annotation() throws Exception {
        return PermissionAspectSystemBypassTest.class
                .getDeclaredMethod("guardedMethod")
                .getAnnotation(RequiresPermission.class);
    }

    @Test
    @DisplayName("system scope bypasses the permission guard explicitly")
    void systemScope_bypassesGuard() throws Exception {
        TenantPermissionService permissionService = mock(TenantPermissionService.class);
        PermissionAspect aspect = new PermissionAspect(permissionService);
        JoinPoint joinPoint = mock(JoinPoint.class);
        RequiresPermission annotation = annotation();

        SystemPermissionContext.runAsSystem(() ->
                aspect.enforceOnMethod(joinPoint, annotation));

        verify(permissionService, never()).currentUserHasPermission(anyString());
    }

    @Test
    @DisplayName("outside system scope the guard still denies")
    void outsideSystemScope_stillDenies() throws Exception {
        TenantPermissionService permissionService = mock(TenantPermissionService.class);
        when(permissionService.currentUserHasPermission(anyString())).thenReturn(false);
        PermissionAspect aspect = new PermissionAspect(permissionService);

        assertThatThrownBy(() -> aspect.enforceOnMethod(mock(JoinPoint.class), annotation()))
                .isInstanceOf(PermissionDeniedException.class);
    }

    @Test
    @DisplayName("nested system scopes restore cleanly")
    void nestedScopes_restoreCleanly() {
        assertThat(SystemPermissionContext.isSystemCall()).isFalse();
        SystemPermissionContext.runAsSystem(() -> {
            assertThat(SystemPermissionContext.isSystemCall()).isTrue();
            SystemPermissionContext.runAsSystem(() ->
                    assertThat(SystemPermissionContext.isSystemCall()).isTrue());
            assertThat(SystemPermissionContext.isSystemCall()).isTrue();
        });
        assertThat(SystemPermissionContext.isSystemCall()).isFalse();
    }
}

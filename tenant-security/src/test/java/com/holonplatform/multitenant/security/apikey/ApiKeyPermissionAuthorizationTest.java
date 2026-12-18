package com.holonplatform.multitenant.security.apikey;

import com.holonplatform.multitenant.PermissionBearingPrincipal;
import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantUserRoleResolver;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;
import com.holonplatform.multitenant.permissions.exception.PermissionDeniedException;
import com.holonplatform.multitenant.permissions.internal.PermissionAspect;
import com.holonplatform.multitenant.permissions.internal.TenantPermissionDatastoreHelper;
import com.holonplatform.multitenant.permissions.internal.VirtualThreadOptimizedTenantPermissionService;
import com.holonplatform.multitenant.permissions.view.TenantRoleManagementService;
import com.holonplatform.multitenant.permissions.view.internal.DefaultSystemDefaultPermissionRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Verifies that an API-key {@link ApiKeyPrincipal} authorizes through {@code @RequiresPermission}
 * via its scopes (tenant-security to tenant-permissions integration).
 */
class ApiKeyPermissionAuthorizationTest {

    private static final String TENANT = "acme";

    private VirtualThreadOptimizedTenantPermissionService permissionService;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
        TenantContext.set(TenantDetails.builder(TENANT).build());

        TenantPermissionDatastoreHelper helper = mock(TenantPermissionDatastoreHelper.class);
        TenantUserRoleResolver roleResolver = mock(TenantUserRoleResolver.class);
        // Even if a matching role existed, a service principal must never use it.
        when(roleResolver.resolve(anyString(), anyString()))
                .thenReturn(Optional.of(new TenantUserRoleResolver.ResolvedTenantUserRole(
                        TENANT, "ADMIN", null)));
        when(helper.findByTenantIdAndRoleNameAndPermission(anyString(), anyString(), anyString()))
                .thenReturn(Optional.empty());

        ObjectProvider<TenantRoleManagementService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(null);

        permissionService = new VirtualThreadOptimizedTenantPermissionService(
                helper, roleResolver, provider, new DefaultSystemDefaultPermissionRegistry());
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    private ApiKeyPrincipal authenticateWithScopes(String... scopes) {
        TenantApiKey key = new TenantApiKey(TENANT, "hsk_testprefix", "reporting-bot",
                "Reporting bot", "hash", Set.of(scopes), Instant.now(), "tester", null);
        ApiKeyPrincipal principal = new ApiKeyPrincipal(key,
                TenantDetails.builder(TENANT).name("Acme").build());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
        return principal;
    }

    private ProtectedService protectedProxy() {
        AspectJProxyFactory factory = new AspectJProxyFactory(new ProtectedServiceImpl());
        factory.addAspect(new PermissionAspect(permissionService));
        return factory.getProxy();
    }

    @Test
    @DisplayName("ApiKeyPrincipal exposes its scopes as PermissionBearingPrincipal grants")
    void principalIsPermissionBearing() {
        ApiKeyPrincipal principal = authenticateWithScopes("REPORTS_READ", "customer-details:READ");

        assertThat(principal).isInstanceOf(PermissionBearingPrincipal.class);
        assertThat(principal.grantedPermissions())
                .containsExactlyInAnyOrder("REPORTS_READ", "customer-details:READ");
    }

    @Test
    @DisplayName("an API key whose scopes include the required permission passes @RequiresPermission")
    void keyWithScopePassesRequiresPermission() {
        authenticateWithScopes("REPORTS_READ");

        assertThat(permissionService.currentUserHasPermission("REPORTS_READ")).isTrue();
        assertThatCode(() -> protectedProxy().readReports()).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("an API key without the required permission is denied")
    void keyWithoutScopeIsDenied() {
        authenticateWithScopes("OTHER_SCOPE");

        assertThat(permissionService.currentUserHasPermission("REPORTS_READ")).isFalse();
        assertThatExceptionOfType(PermissionDeniedException.class)
                .isThrownBy(() -> protectedProxy().readReports());
    }

    @Test
    @DisplayName("an API key cannot reach a role-only guarded endpoint unless its scopes name it")
    void keyCannotUseRolePermissions() {
        authenticateWithScopes("REPORTS_READ");

        assertThat(permissionService.currentUserHasPermission("ADMIN")).isFalse();
        assertThatExceptionOfType(PermissionDeniedException.class)
                .isThrownBy(() -> protectedProxy().adminOnly());
    }

    @Test
    @DisplayName("an API key whose scopes name ADMIN may reach the role-only guarded endpoint")
    void keyWithAdminScopePassesRoleOnlyGuard() {
        authenticateWithScopes("ADMIN");

        assertThatCode(() -> protectedProxy().adminOnly()).doesNotThrowAnyException();
    }

    interface ProtectedService {
        void readReports();
        void adminOnly();
    }

    static class ProtectedServiceImpl implements ProtectedService {
        @Override
        @RequiresPermission("REPORTS_READ")
        public void readReports() {
        }

        @Override
        @RequiresPermission("ADMIN")
        public void adminOnly() {
        }
    }
}

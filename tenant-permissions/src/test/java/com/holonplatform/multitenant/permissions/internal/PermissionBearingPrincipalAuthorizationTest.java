package com.holonplatform.multitenant.permissions.internal;

import com.holonplatform.auth.AuthContext;
import com.holonplatform.core.Context;
import com.holonplatform.multitenant.PermissionBearingPrincipal;
import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantUserRoleResolver;
import com.holonplatform.multitenant.TenantUserRoleResolver.ResolvedTenantUserRole;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;
import com.holonplatform.multitenant.permissions.exception.PermissionDeniedException;
import com.holonplatform.multitenant.permissions.view.TenantRoleManagementService;
import com.holonplatform.multitenant.permissions.view.internal.DefaultSystemDefaultPermissionRegistry;
import com.holonplatform.spring.security.SpringSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Verifies that principals carrying their own permissions (API keys / service accounts) are
 * authorized from those grants by {@link VirtualThreadOptimizedTenantPermissionService} and the
 * {@link PermissionAspect}, while normal role-resolved users keep the existing behaviour.
 */
class PermissionBearingPrincipalAuthorizationTest {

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
        when(helper.findByTenantIdAndRoleNameAndPermission(anyString(), anyString(), anyString()))
                .thenAnswer(inv -> Optional.ofNullable(
                        store.get(key(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2)))));
        when(helper.findByTenantIdAndRoleName(anyString(), anyString())).thenAnswer(inv -> {
            String tenantId = inv.getArgument(0);
            String role = inv.getArgument(1);
            return store.values().stream()
                    .filter(e -> e.getTenantId().equals(tenantId) && e.getRoleName().equals(role))
                    .toList();
        });

        roleResolver = mock(TenantUserRoleResolver.class);
        when(roleResolver.resolve(anyString(), anyString()))
                .thenReturn(Optional.of(new ResolvedTenantUserRole(TENANT, "DRIVER", null)));

        ObjectProvider<TenantRoleManagementService> emptyProvider = mock(ObjectProvider.class);
        when(emptyProvider.getIfAvailable()).thenReturn(null);

        service = new VirtualThreadOptimizedTenantPermissionService(
                helper, roleResolver, emptyProvider, new DefaultSystemDefaultPermissionRegistry());

        Context.get().classLoaderScope().orElseThrow()
                .put(AuthContext.CONTEXT_KEY, SpringSecurity.authContext());
        TenantContext.set(TenantDetails.builder(TENANT).build());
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

    private void grant(String role, String... permissions) {
        for (String permission : permissions) {
            store.put(key(TENANT, role, permission), new PermissionEntity(TENANT, role, permission));
        }
    }

    private void authenticateAsPermissionBearing(String... scopes) {
        List<GrantedAuthority> authorities = new ArrayList<>();
        for (String scope : scopes) {
            authorities.add(new SimpleGrantedAuthority(scope));
        }
        PermissionBearingPrincipal principal = () -> Set.of(scopes);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, "n/a", authorities));
    }

    private void authenticateAsUser(String email) {
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken(email, "n/a", "ROLE_USER"));
    }

    private ProtectedService protectedProxy() {
        AspectJProxyFactory factory = new AspectJProxyFactory(new ProtectedServiceImpl());
        factory.addAspect(new PermissionAspect(service));
        return factory.getProxy();
    }

    @Test
    @DisplayName("a permission-bearing principal with the required scope passes currentUserHasPermission")
    void principalWithScopeIsAuthorized() {
        authenticateAsPermissionBearing("REPORTS_READ");

        assertThat(service.currentUserHasPermission("REPORTS_READ")).isTrue();
        assertThat(service.currentUserHasPermission("REPORTS_WRITE")).isFalse();
    }

    @Test
    @DisplayName("a permission-bearing principal with the scope passes @RequiresPermission")
    void principalWithScopePassesRequiresPermission() {
        authenticateAsPermissionBearing("REPORTS_READ");

        assertThatCode(() -> protectedProxy().readReports()).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("a permission-bearing principal without the scope is denied by @RequiresPermission")
    void principalWithoutScopeIsDenied() {
        authenticateAsPermissionBearing("OTHER_SCOPE");

        assertThatExceptionOfType(PermissionDeniedException.class)
                .isThrownBy(() -> protectedProxy().readReports())
                .satisfies(ex -> assertThat(ex.getPermission()).isEqualTo("REPORTS_READ"));
    }

    @Test
    @DisplayName("a permission-bearing principal never inherits role permissions, even a matching principal name")
    void principalDoesNotFallBackToRolePermissions() {
        // Even if role resolution were configured to grant ADMIN's wildcard to any name, the
        // principal's own grant set is authoritative: a service principal must not exceed its scopes.
        grant("ADMIN", "*");
        when(roleResolver.resolve(anyString(), anyString()))
                .thenReturn(Optional.of(new ResolvedTenantUserRole(TENANT, "ADMIN", null)));
        authenticateAsPermissionBearing("REPORTS_READ");

        assertThat(service.currentUserHasPermission("ADMIN")).isFalse();
        // "role-only" guarded endpoint: no ADMIN scope => denied despite the ADMIN role wildcard.
        assertThatExceptionOfType(PermissionDeniedException.class)
                .isThrownBy(() -> protectedProxy().adminOnly());
    }

    @Test
    @DisplayName("a permission-bearing principal granted ADMIN scope may reach role-only guarded endpoints")
    void principalWithRoleNamedScopePassesRoleOnlyGuard() {
        authenticateAsPermissionBearing("ADMIN");

        assertThatCode(() -> protectedProxy().adminOnly()).doesNotThrowAnyException();
        assertThat(service.currentUserHasPermission("ADMIN")).isTrue();
    }

    @Test
    @DisplayName("the '*' wildcard scope grants any permission, matching the flat store semantics")
    void wildcardScopeGrantsAnyPermission() {
        authenticateAsPermissionBearing("*");

        assertThat(service.currentUserHasPermission("REPORTS_READ")).isTrue();
        assertThat(service.currentUserHasPermission("ADMIN")).isTrue();
        assertThatCode(() -> protectedProxy().readReports()).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("view:action scoped permissions match the principal's exact scope")
    void principalScopeMatchesViewActionPermission() {
        authenticateAsPermissionBearing("customer-details:CREATE");

        assertThat(service.currentUserHasPermission("customer-details:CREATE")).isTrue();
        assertThat(service.currentUserHasPermission("customer-details:DELETE")).isFalse();
    }

    @Test
    @DisplayName("a normal user (non permission-bearing principal) keeps role-based authorization")
    void normalUserIsUnaffected() {
        grant("DRIVER", "VIEW_FINANCIALS");
        authenticateAsUser("alice@acme.com");

        assertThat(service.currentUserHasPermission("VIEW_FINANCIALS")).isTrue();
        assertThat(service.currentUserHasPermission("MANAGE_DELIVERIES")).isFalse();
        assertThatCode(() -> protectedProxy().viewFinancials()).doesNotThrowAnyException();
        assertThatExceptionOfType(PermissionDeniedException.class)
                .isThrownBy(() -> protectedProxy().adminOnly());
    }

    @Test
    @DisplayName("null permission fails closed")
    void nullPermissionFailsClosed() {
        authenticateAsPermissionBearing("REPORTS_READ");

        assertThat(service.currentUserHasPermission((String) null)).isFalse();
    }

    interface ProtectedService {
        void readReports();
        void adminOnly();
        void viewFinancials();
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

        @Override
        @RequiresPermission("VIEW_FINANCIALS")
        public void viewFinancials() {
        }
    }
}

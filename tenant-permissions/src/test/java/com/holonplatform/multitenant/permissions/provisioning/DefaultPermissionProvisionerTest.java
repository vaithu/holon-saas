package com.holonplatform.multitenant.permissions.provisioning;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.onboarding.event.TenantOnboardingCompletedEvent;
import com.holonplatform.multitenant.permissions.SystemPermissionContext;
import com.holonplatform.multitenant.permissions.TenantPermissionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * Tests {@link DefaultPermissionProvisioner}: baseline seeding on tenant activation, per-plan
 * grants from a {@link PlanPermissionDefaultsProvider}, the system/tenant context it runs under
 * and its failure handling.
 */
class DefaultPermissionProvisionerTest {

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @SuppressWarnings("unchecked")
    private ObjectProvider<TenantPermissionService> permissionProvider(TenantPermissionService service) {
        ObjectProvider<TenantPermissionService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(service);
        return provider;
    }

    @SuppressWarnings("unchecked")
    private ObjectProvider<PlanPermissionDefaultsProvider> planProvider(PlanPermissionDefaultsProvider defaults) {
        ObjectProvider<PlanPermissionDefaultsProvider> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(defaults);
        return provider;
    }

    private TenantDetails tenant(String tenantId, TenantPlan plan) {
        return TenantDetails.builder(tenantId).plan(plan).build();
    }

    @Test
    void seedsTheBaselinePermissionsInsideASystemScopeWithTheTenantBound() {
        TenantPermissionService service = mock(TenantPermissionService.class);
        AtomicReference<String> boundTenant = new AtomicReference<>();
        AtomicBoolean systemCall = new AtomicBoolean(false);
        doAnswer(invocation -> {
            boundTenant.set(TenantContext.get().map(TenantDetails::tenantId).orElse(null));
            systemCall.set(SystemPermissionContext.isSystemCall());
            return null;
        }).when(service).seedDefaultPermissions("acme");

        DefaultPermissionProvisioner provisioner = new DefaultPermissionProvisioner(
                permissionProvider(service), planProvider(null));

        provisioner.provision(tenant("acme", TenantPlan.PROFESSIONAL));

        // Permission writes are @RequiresPermission-guarded and tenant-scoped, so both the
        // system marker and the tenant binding are mandatory during seeding.
        assertThat(boundTenant.get()).isEqualTo("acme");
        assertThat(systemCall.get()).isTrue();
        verify(service).seedDefaultPermissions("acme");
        // The thread binding must not leak after provisioning.
        assertThat(TenantContext.get()).isEmpty();
        assertThat(SystemPermissionContext.isSystemCall()).isFalse();
    }

    @Test
    void appliesPlanSpecificGrantsFromTheProvider() {
        TenantPermissionService service = mock(TenantPermissionService.class);
        Map<String, Set<String>> defaults = new LinkedHashMap<>();
        defaults.put("ACCOUNTANT", new LinkedHashSet<>(Set.of("VIEW_FINANCIALS", "APPROVE_INVOICE")));
        PlanPermissionDefaultsProvider provider = plan -> {
            assertThat(plan).isEqualTo(TenantPlan.PROFESSIONAL);
            return defaults;
        };

        DefaultPermissionProvisioner provisioner = new DefaultPermissionProvisioner(
                permissionProvider(service), planProvider(provider));

        provisioner.provision(tenant("acme", TenantPlan.PROFESSIONAL));

        verify(service).seedDefaultPermissions("acme");
        // grantPermissions (not setPermissions) so an existing customisation is never wiped.
        verify(service).grantPermissions("acme", "ACCOUNTANT",
                Set.of("VIEW_FINANCIALS", "APPROVE_INVOICE"));
        verify(service, never()).setPermissions(anyString(), anyString(), anySet());
    }

    @Test
    void skipsBlankRolesAndPermissions() {
        TenantPermissionService service = mock(TenantPermissionService.class);
        Map<String, Set<String>> defaults = new LinkedHashMap<>();
        defaults.put(" ", Set.of("IGNORED"));
        defaults.put("DRIVER", new LinkedHashSet<>(java.util.Arrays.asList(" MANAGE_DELIVERIES ", null, "")));
        defaults.put("EMPTY", Set.of());

        DefaultPermissionProvisioner provisioner = new DefaultPermissionProvisioner(
                permissionProvider(service),
                planProvider(plan -> defaults));

        provisioner.provision(tenant("acme", TenantPlan.FREE));

        verify(service).grantPermissions("acme", "DRIVER", Set.of("MANAGE_DELIVERIES"));
        verify(service, times(1)).grantPermissions(anyString(), anyString(), anySet());
    }

    @Test
    void worksWithoutAPlanDefaultsProvider() {
        TenantPermissionService service = mock(TenantPermissionService.class);
        DefaultPermissionProvisioner provisioner = new DefaultPermissionProvisioner(
                permissionProvider(service), planProvider(null));

        provisioner.provision(tenant("acme", TenantPlan.FREE));

        verify(service).seedDefaultPermissions("acme");
        verify(service, never()).grantPermissions(anyString(), anyString(), anySet());
    }

    @Test
    void toleratesAPlanProviderThatReturnsNull() {
        TenantPermissionService service = mock(TenantPermissionService.class);
        DefaultPermissionProvisioner provisioner = new DefaultPermissionProvisioner(
                permissionProvider(service), planProvider(plan -> null));

        provisioner.provision(tenant("acme", TenantPlan.STARTER));

        verify(service).seedDefaultPermissions("acme");
        verify(service, never()).grantPermissions(anyString(), anyString(), anySet());
    }

    @Test
    void logsAndSwallowsProvisioningFailures() {
        TenantPermissionService service = mock(TenantPermissionService.class);
        doThrow(new IllegalStateException("datastore down")).when(service).seedDefaultPermissions("acme");
        DefaultPermissionProvisioner provisioner = new DefaultPermissionProvisioner(
                permissionProvider(service), planProvider(null));

        // The tenant is already ACTIVE when onboarding completes: rethrowing would strand it.
        provisioner.provision(tenant("acme", TenantPlan.FREE));

        verify(service).seedDefaultPermissions("acme");
        // The system/tenant scope must still be unwound after the failure.
        assertThat(SystemPermissionContext.isSystemCall()).isFalse();
        assertThat(TenantContext.get()).isEmpty();
    }

    @Test
    void doesNothingWhenNoPermissionServiceIsAvailable() {
        DefaultPermissionProvisioner provisioner = new DefaultPermissionProvisioner(
                permissionProvider(null), planProvider(null));

        provisioner.provision(tenant("acme", TenantPlan.FREE));

        assertThat(TenantContext.get()).isEmpty();
    }

    @Test
    void listensForTenantOnboardingCompletion() {
        TenantPermissionService service = mock(TenantPermissionService.class);
        DefaultPermissionProvisioner provisioner = new DefaultPermissionProvisioner(
                permissionProvider(service), planProvider(null));
        TenantDetails tenant = tenant("acme", TenantPlan.PROFESSIONAL);

        provisioner.onTenantOnboardingCompleted(new TenantOnboardingCompletedEvent(this, tenant));

        verify(service).seedDefaultPermissions("acme");

        // A null event is tolerated (defensive: Spring never passes null, but tests and manual
        // invocation might).
        provisioner.onTenantOnboardingCompleted(null);
        verifyNoMoreInteractions(service);
    }
}

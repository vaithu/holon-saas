package com.holonplatform.multitenant.permissions.audit;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantUserRoleResolver;
import com.holonplatform.multitenant.permissions.internal.TenantPermissionDatastoreHelper;
import com.holonplatform.multitenant.permissions.internal.VirtualThreadOptimizedTenantPermissionService;
import com.holonplatform.multitenant.permissions.view.SystemDefaultPermissionRegistry;
import com.holonplatform.multitenant.permissions.view.TenantRoleManagementService;
import com.holonplatform.multitenant.permissions.view.ViewRegistry;
import com.holonplatform.multitenant.permissions.view.internal.DefaultTenantRoleManagementService;
import com.holonplatform.multitenant.permissions.internal.TenantRoleManagementDatastoreHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * Verifies that permission and role changes publish {@link TenantAccessChangeEvent}s (the
 * decoupled audit channel, since tenant-audit depends on this module and a direct call would be a
 * reactor cycle) and that a broken audit listener cannot fail the change itself.
 */
class TenantAccessChangeEventTest {

    /**
     * The services under test are tenant-scoped and refuse a caller-supplied tenant id when
     * nothing is bound to the thread, so each test binds the tenant it writes to — which is what
     * a request-bound caller does in production.
     */
    @BeforeEach
    void bindTenant() {
        TenantContext.set(TenantDetails.builder("acme").build());
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
        TenantContext.clear();
    }

    private void authenticateAs(String user) {
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken(user, "n/a", "ROLE_ADMIN"));
    }

    /**
     * ApplicationEventPublisher.publishEvent takes an Object, so a method reference to
     * List&lt;TenantAccessChangeEvent&gt;::add does not type-check; filter the published object instead.
     */
    private static ApplicationEventPublisher publisherFor(List<TenantAccessChangeEvent> events) {
        return event -> {
            if (event instanceof TenantAccessChangeEvent accessChangeEvent) {
                events.add(accessChangeEvent);
            }
        };
    }

    @SuppressWarnings("unchecked")
    private ObjectProvider<TenantRoleManagementService> emptyRoleManagementProvider() {
        ObjectProvider<TenantRoleManagementService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(null);
        return provider;
    }

    private VirtualThreadOptimizedTenantPermissionService permissionService(
            TenantPermissionDatastoreHelper datastoreHelper, ApplicationEventPublisher publisher) {
        return new VirtualThreadOptimizedTenantPermissionService(
                datastoreHelper,
                mock(TenantUserRoleResolver.class),
                emptyRoleManagementProvider(),
                mock(SystemDefaultPermissionRegistry.class),
                publisher);
    }

    private DefaultTenantRoleManagementService roleManagementService(
            TenantRoleManagementDatastoreHelper datastoreHelper,
            SystemDefaultPermissionRegistry defaultPermissionRegistry,
            ApplicationEventPublisher publisher) {
        return new DefaultTenantRoleManagementService(
                datastoreHelper,
                mock(ViewRegistry.class),
                defaultPermissionRegistry,
                mock(TenantUserRoleResolver.class),
                publisher);
    }

    // -------------------------------------------------------------------------
    // Permission service
    // -------------------------------------------------------------------------

    @Test
    void grantPermissionsPublishesAnAccessChangeEvent() {
        TenantPermissionDatastoreHelper datastoreHelper = mock(TenantPermissionDatastoreHelper.class);
        when(datastoreHelper.findByTenantIdAndRoleNameAndPermission(anyString(), anyString(), anyString()))
                .thenReturn(java.util.Optional.empty());
        List<TenantAccessChangeEvent> events = new ArrayList<>();
        authenticateAs("alice@acme.com");

        VirtualThreadOptimizedTenantPermissionService service =
                permissionService(datastoreHelper, publisherFor(events));

        service.grantPermissions("acme", "ACCOUNTANT", Set.of("VIEW_FINANCIALS"));

        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.getTenantId()).isEqualTo("acme");
            assertThat(event.getType()).isEqualTo(TenantAccessChangeType.PERMISSIONS_GRANTED);
            assertThat(event.getSubject()).isEqualTo("ACCOUNTANT");
            assertThat(event.getActor()).isEqualTo("alice@acme.com");
            assertThat(event.getDetail()).contains("VIEW_FINANCIALS");
            assertThat(event.getOccurredAt()).isNotNull();
        });
    }

    @Test
    void revokeAndClearPublishTheirOwnChangeTypes() {
        TenantPermissionDatastoreHelper datastoreHelper = mock(TenantPermissionDatastoreHelper.class);
        List<TenantAccessChangeEvent> events = new ArrayList<>();
        VirtualThreadOptimizedTenantPermissionService service =
                permissionService(datastoreHelper, publisherFor(events));

        service.revokePermissions("acme", "ACCOUNTANT", Set.of("VIEW_FINANCIALS"));
        service.clearPermissions("acme");

        assertThat(events).extracting(TenantAccessChangeEvent::getType).containsExactly(
                TenantAccessChangeType.PERMISSIONS_REVOKED,
                TenantAccessChangeType.PERMISSIONS_CLEARED);
        // No authentication on the thread: bootstrap writes are attributed to system.
        assertThat(events).extracting(TenantAccessChangeEvent::getActor).containsOnly("system");
    }

    @Test
    void seedDefaultPermissionsPublishesAnAccessChangeEvent() {
        TenantPermissionDatastoreHelper datastoreHelper = mock(TenantPermissionDatastoreHelper.class);
        when(datastoreHelper.findByTenantIdAndRoleNameAndPermission(anyString(), anyString(), anyString()))
                .thenReturn(java.util.Optional.empty());
        List<TenantAccessChangeEvent> events = new ArrayList<>();
        VirtualThreadOptimizedTenantPermissionService service =
                permissionService(datastoreHelper, publisherFor(events));

        service.seedDefaultPermissions("acme");

        assertThat(events).singleElement().extracting(TenantAccessChangeEvent::getType)
                .isEqualTo(TenantAccessChangeType.DEFAULT_PERMISSIONS_SEEDED);
    }

    @Test
    void aFailingAuditListenerDoesNotBreakThePermissionChange() {
        TenantPermissionDatastoreHelper datastoreHelper = mock(TenantPermissionDatastoreHelper.class);
        when(datastoreHelper.findByTenantIdAndRoleNameAndPermission(anyString(), anyString(), anyString()))
                .thenReturn(java.util.Optional.empty());
        ApplicationEventPublisher failingPublisher = event -> {
            throw new IllegalStateException("audit listener blew up");
        };
        VirtualThreadOptimizedTenantPermissionService service =
                permissionService(datastoreHelper, failingPublisher);

        // The grant itself must succeed; auditing is best-effort.
        service.grantPermissions("acme", "ACCOUNTANT", Set.of("VIEW_FINANCIALS"));

        verify(datastoreHelper).save(any());
    }

    // -------------------------------------------------------------------------
    // Role management service
    // -------------------------------------------------------------------------

    @Test
    void roleLifecyclePublishesAccessChangeEvents() {
        TenantRoleManagementDatastoreHelper datastoreHelper = mock(TenantRoleManagementDatastoreHelper.class);
        SystemDefaultPermissionRegistry defaultPermissionRegistry = mock(SystemDefaultPermissionRegistry.class);
        when(defaultPermissionRegistry.isSystemRole("AUDITOR")).thenReturn(false);
        List<TenantAccessChangeEvent> events = new ArrayList<>();
        authenticateAs("owner@acme.com");

        DefaultTenantRoleManagementService service = roleManagementService(
                datastoreHelper, defaultPermissionRegistry, publisherFor(events));

        service.createCustomRole("acme", "auditor", "Auditor", "Read-only auditor", "MEMBER");
        service.setActionOverride("acme", "auditor", "customer-details", "read", true);
        service.resetViewToDefault("acme", "auditor", "customer-details");
        service.resetRoleToDefault("acme", "auditor");
        service.deleteCustomRole("acme", "auditor");

        assertThat(events).extracting(TenantAccessChangeEvent::getType).containsExactly(
                TenantAccessChangeType.ROLE_CREATED,
                TenantAccessChangeType.ROLE_OVERRIDE_CHANGED,
                TenantAccessChangeType.ROLE_VIEW_RESET,
                TenantAccessChangeType.ROLE_RESET,
                TenantAccessChangeType.ROLE_DELETED);
        // Role names are normalised to upper case in the subject, matching the stored row.
        assertThat(events).extracting(TenantAccessChangeEvent::getSubject).containsOnly("AUDITOR");
        assertThat(events).extracting(TenantAccessChangeEvent::getActor).containsOnly("owner@acme.com");
    }

    @Test
    void aFailingAuditListenerDoesNotBreakTheRoleChange() {
        TenantRoleManagementDatastoreHelper datastoreHelper = mock(TenantRoleManagementDatastoreHelper.class);
        SystemDefaultPermissionRegistry defaultPermissionRegistry = mock(SystemDefaultPermissionRegistry.class);
        when(defaultPermissionRegistry.isSystemRole(anyString())).thenReturn(false);
        ApplicationEventPublisher failingPublisher = event -> {
            throw new IllegalStateException("audit listener blew up");
        };
        DefaultTenantRoleManagementService service = roleManagementService(
                datastoreHelper, defaultPermissionRegistry, failingPublisher);

        service.createCustomRole("acme", "auditor", "Auditor", "Read-only auditor", null);
        service.setActionOverride("acme", "auditor", "customer-details", "read", false);

        verify(datastoreHelper).saveCustomRole(any());
        verify(datastoreHelper).saveOverride(any());
    }
}

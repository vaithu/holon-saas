package com.holonplatform.multitenant.permissions.view.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantUserRoleResolver;
import com.holonplatform.multitenant.cache.CacheInvalidationBroadcaster;
import com.holonplatform.multitenant.cache.CacheInvalidationEvent;
import com.holonplatform.multitenant.permissions.cache.InMemoryCacheInvalidationBroadcaster;
import com.holonplatform.multitenant.permissions.internal.TenantPermissionOverrideEntity;
import com.holonplatform.multitenant.permissions.internal.TenantRoleManagementDatastoreHelper;
import com.holonplatform.multitenant.permissions.internal.VirtualThreadOptimizedTenantPermissionService;
import com.holonplatform.multitenant.permissions.view.SystemDefaultPermissionRegistry;
import com.holonplatform.multitenant.permissions.view.ViewRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Cross-instance invalidation tests for {@link DefaultTenantRoleManagementService}'s
 * permission-evaluation cache. Sibling instances are simulated with a shared in-memory
 * broadcaster; no Redis is involved.
 */
class DefaultTenantRoleManagementServiceInvalidationTest {

    private static final String CACHE_NAME = DefaultTenantRoleManagementService.CACHE_NAME;
    private static final String TENANT_ID = "acme";
    private static final String ROLE = "SALESMAN";
    private static final String VIEW_ID = "customer-details";
    private static final String ACTION = "READ";

    private TenantRoleManagementDatastoreHelper datastoreHelper;
    private ViewRegistry viewRegistry;
    private SystemDefaultPermissionRegistry defaultPermissionRegistry;
    private TenantUserRoleResolver roleResolver;
    private InMemoryCacheInvalidationBroadcaster broadcaster;

    @BeforeEach
    void setUp() {
        TenantContext.set(TenantDetails.builder(TENANT_ID).build());
        datastoreHelper = mock(TenantRoleManagementDatastoreHelper.class);
        viewRegistry = mock(ViewRegistry.class);
        defaultPermissionRegistry = mock(SystemDefaultPermissionRegistry.class);
        roleResolver = mock(TenantUserRoleResolver.class);

        when(datastoreHelper.findOverride(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(Optional.empty());
        when(datastoreHelper.findCustomRole(anyString(), anyString())).thenReturn(Optional.empty());
        when(defaultPermissionRegistry.isDefaultAllowed(anyString(), anyString(), anyString()))
                .thenReturn(false);

        broadcaster = new InMemoryCacheInvalidationBroadcaster();
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private DefaultTenantRoleManagementService newService(
            CacheInvalidationBroadcaster invalidationBroadcaster) {
        return new DefaultTenantRoleManagementService(
                datastoreHelper, viewRegistry, defaultPermissionRegistry, roleResolver,
                (ApplicationEventPublisher) null, invalidationBroadcaster);
    }

    @Test
    @DisplayName("setActionOverride publishes a full clear and evicts the role locally")
    void setActionOverride_publishesFullClear() {
        DefaultTenantRoleManagementService service = newService(broadcaster);
        assertThat(service.isActionPermitted(TENANT_ID, ROLE, VIEW_ID, ACTION)).isFalse();
        verify(datastoreHelper, times(1)).findOverride(TENANT_ID, ROLE, VIEW_ID, ACTION);

        when(datastoreHelper.findOverride(TENANT_ID, ROLE, VIEW_ID, ACTION))
                .thenReturn(Optional.of(new TenantPermissionOverrideEntity(
                        TENANT_ID, ROLE, VIEW_ID, ACTION, true)));
        service.setActionOverride(TENANT_ID, ROLE, VIEW_ID, ACTION, true);

        List<CacheInvalidationEvent> events = broadcaster.getPublishedEvents();
        assertThat(events).hasSize(1);
        assertThat(events.get(0).cacheName()).isEqualTo(CACHE_NAME);
        assertThat(events.get(0).isClearAll()).isTrue();
        assertThat(events.get(0).key()).isNull();

        assertThat(service.isActionPermitted(TENANT_ID, ROLE, VIEW_ID, ACTION)).isTrue();
        verify(datastoreHelper, times(2)).findOverride(TENANT_ID, ROLE, VIEW_ID, ACTION);
    }

    @Test
    @DisplayName("a sibling instance clears its evaluation cache on a remote clear event")
    void siblingInstance_clearsOnRemoteClear() {
        DefaultTenantRoleManagementService instanceA = newService(broadcaster);
        DefaultTenantRoleManagementService instanceB = newService(broadcaster);

        instanceB.isActionPermitted(TENANT_ID, ROLE, VIEW_ID, ACTION);
        TenantContextTemplate.run(TenantDetails.builder("umbrella").build(),
                () -> instanceB.isActionPermitted("umbrella", ROLE, VIEW_ID, ACTION));

        instanceA.setActionOverride(TENANT_ID, ROLE, VIEW_ID, ACTION, true);

        instanceB.isActionPermitted(TENANT_ID, ROLE, VIEW_ID, ACTION);
        TenantContextTemplate.run(TenantDetails.builder("umbrella").build(),
                () -> instanceB.isActionPermitted("umbrella", ROLE, VIEW_ID, ACTION));

        verify(datastoreHelper, times(2)).findOverride(TENANT_ID, ROLE, VIEW_ID, ACTION);
        verify(datastoreHelper, times(2)).findOverride("umbrella", ROLE, VIEW_ID, ACTION);
        assertThat(broadcaster.getPublishedEvents()).hasSize(1);
    }

    @Test
    @DisplayName("a remote entry event evicts only the matching evaluation key")
    void remoteEntryEvent_evictsOnlyMatchingKey() {
        DefaultTenantRoleManagementService service = newService(broadcaster);
        service.isActionPermitted(TENANT_ID, ROLE, "view-a", ACTION);
        service.isActionPermitted(TENANT_ID, ROLE, "view-b", ACTION);

        broadcaster.publish(CacheInvalidationEvent.entry(
                CACHE_NAME, TENANT_ID + ":" + ROLE + ":view-a:" + ACTION));

        assertThat(broadcaster.getPublishedEvents()).hasSize(1);

        service.isActionPermitted(TENANT_ID, ROLE, "view-a", ACTION);
        service.isActionPermitted(TENANT_ID, ROLE, "view-b", ACTION);

        verify(datastoreHelper, times(2)).findOverride(TENANT_ID, ROLE, "view-a", ACTION);
        verify(datastoreHelper, times(1)).findOverride(TENANT_ID, ROLE, "view-b", ACTION);
        assertThat(broadcaster.getPublishedEvents()).hasSize(1);
    }

    @Test
    @DisplayName("an event for a different cache is ignored")
    void eventForDifferentCache_isIgnored() {
        DefaultTenantRoleManagementService service = newService(broadcaster);
        service.isActionPermitted(TENANT_ID, ROLE, VIEW_ID, ACTION);

        broadcaster.publish(CacheInvalidationEvent.clear(
                VirtualThreadOptimizedTenantPermissionService.CACHE_NAME));

        service.isActionPermitted(TENANT_ID, ROLE, VIEW_ID, ACTION);
        verify(datastoreHelper, times(1)).findOverride(TENANT_ID, ROLE, VIEW_ID, ACTION);
    }

    @Test
    @DisplayName("a null broadcaster falls back to local-only eviction")
    void nullBroadcaster_invalidationStillWorks() {
        DefaultTenantRoleManagementService service = new DefaultTenantRoleManagementService(
                datastoreHelper, viewRegistry, defaultPermissionRegistry, roleResolver,
                (ApplicationEventPublisher) null, null);
        assertThat(service.isActionPermitted(TENANT_ID, ROLE, VIEW_ID, ACTION)).isFalse();

        when(datastoreHelper.findOverride(TENANT_ID, ROLE, VIEW_ID, ACTION))
                .thenReturn(Optional.of(new TenantPermissionOverrideEntity(
                        TENANT_ID, ROLE, VIEW_ID, ACTION, true)));
        assertThatCode(() -> service.setActionOverride(TENANT_ID, ROLE, VIEW_ID, ACTION, true))
                .doesNotThrowAnyException();

        assertThat(service.isActionPermitted(TENANT_ID, ROLE, VIEW_ID, ACTION)).isTrue();
        verify(datastoreHelper, times(2)).findOverride(TENANT_ID, ROLE, VIEW_ID, ACTION);
    }

    @Test
    @DisplayName("a broadcaster that throws does not fail the role write")
    void throwingBroadcaster_doesNotFailWrite() {
        CacheInvalidationBroadcaster failing = mock(CacheInvalidationBroadcaster.class);
        doThrow(new RuntimeException("transport down")).when(failing).publish(any());
        DefaultTenantRoleManagementService service = newService(failing);
        assertThat(service.isActionPermitted(TENANT_ID, ROLE, VIEW_ID, ACTION)).isFalse();

        when(datastoreHelper.findOverride(TENANT_ID, ROLE, VIEW_ID, ACTION))
                .thenReturn(Optional.of(new TenantPermissionOverrideEntity(
                        TENANT_ID, ROLE, VIEW_ID, ACTION, true)));
        assertThatCode(() -> service.setActionOverride(TENANT_ID, ROLE, VIEW_ID, ACTION, true))
                .doesNotThrowAnyException();

        assertThat(service.isActionPermitted(TENANT_ID, ROLE, VIEW_ID, ACTION)).isTrue();
        verify(datastoreHelper, times(2)).findOverride(TENANT_ID, ROLE, VIEW_ID, ACTION);
        verify(failing, times(1)).publish(any());
    }
}

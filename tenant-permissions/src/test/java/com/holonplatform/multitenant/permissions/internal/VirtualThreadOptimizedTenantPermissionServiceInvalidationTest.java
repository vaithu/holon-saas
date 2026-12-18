package com.holonplatform.multitenant.permissions.internal;

import com.holonplatform.auth.AuthContext;
import com.holonplatform.core.Context;
import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantUserRoleResolver;
import com.holonplatform.multitenant.TenantUserRoleResolver.ResolvedTenantUserRole;
import com.holonplatform.multitenant.cache.CacheInvalidationBroadcaster;
import com.holonplatform.multitenant.cache.CacheInvalidationEvent;
import com.holonplatform.multitenant.cache.CacheInvalidationListener;
import com.holonplatform.multitenant.cache.CacheInvalidationPrefixEvent;
import com.holonplatform.multitenant.permissions.cache.InMemoryCacheInvalidationBroadcaster;
import com.holonplatform.multitenant.permissions.view.TenantRoleManagementService;
import com.holonplatform.multitenant.permissions.view.internal.DefaultSystemDefaultPermissionRegistry;
import com.holonplatform.spring.security.SpringSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cache.Cache;
import org.springframework.cache.concurrent.ConcurrentMapCache;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Cross-instance invalidation tests for {@link VirtualThreadOptimizedTenantPermissionService}'s
 * user-resolution cache. Sibling instances are simulated with a shared in-memory broadcaster.
 */
class VirtualThreadOptimizedTenantPermissionServiceInvalidationTest {

    private static final String CACHE_NAME = VirtualThreadOptimizedTenantPermissionService.CACHE_NAME;

    private TenantPermissionDatastoreHelper datastoreHelper;
    private TenantUserRoleResolver roleResolver;
    private Map<String, AtomicInteger> resolutions;
    private InMemoryCacheInvalidationBroadcaster broadcaster;

    @BeforeEach
    void setUp() {
        Context.get().classLoaderScope()
                .orElseThrow()
                .put(AuthContext.CONTEXT_KEY, SpringSecurity.authContext());

        datastoreHelper = mock(TenantPermissionDatastoreHelper.class);
        when(datastoreHelper.findByTenantIdAndRoleNameAndPermission(anyString(), anyString(), anyString()))
                .thenReturn(Optional.empty());

        resolutions = new ConcurrentHashMap<>();
        roleResolver = mock(TenantUserRoleResolver.class);
        when(roleResolver.resolve(anyString(), anyString())).thenAnswer(inv -> {
            String tenantId = inv.getArgument(0);
            String email = inv.getArgument(1);
            resolutions.computeIfAbsent(tenantId + "|" + email, k -> new AtomicInteger()).incrementAndGet();
            return Optional.of(new ResolvedTenantUserRole(tenantId, "MEMBER", "ADMIN"));
        });

        broadcaster = new InMemoryCacheInvalidationBroadcaster();
    }

    @AfterEach
    void cleanup() {
        Context.get().classLoaderScope().ifPresent(scope -> scope.remove(AuthContext.CONTEXT_KEY));
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @SuppressWarnings("unchecked")
    private ObjectProvider<TenantRoleManagementService> emptyRoleProvider() {
        ObjectProvider<TenantRoleManagementService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(null);
        return provider;
    }

    private VirtualThreadOptimizedTenantPermissionService newService(
            CacheInvalidationBroadcaster invalidationBroadcaster) {
        return new VirtualThreadOptimizedTenantPermissionService(
                datastoreHelper, roleResolver, emptyRoleProvider(),
                new DefaultSystemDefaultPermissionRegistry(), null, invalidationBroadcaster);
    }

    private void authenticateAs(String tenantId, String email) {
        TenantContext.set(TenantDetails.builder(tenantId).build());
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken(email, "n/a", "ROLE_USER"));
    }

    /** Triggers role resolution (and therefore a cache fill) for the given user. */
    private void resolveUser(VirtualThreadOptimizedTenantPermissionService service,
                             String tenantId, String email) {
        authenticateAs(tenantId, email);
        service.currentUserHasPermission("X");
    }

    private int resolutionCount(String tenantId, String email) {
        AtomicInteger count = resolutions.get(tenantId + "|" + email);
        return count == null ? 0 : count.get();
    }

    @Test
    @DisplayName("invalidateUserCache publishes the exact entry key and evicts only that user")
    void invalidateUserCache_publishesEntryEvent() {
        VirtualThreadOptimizedTenantPermissionService service = newService(broadcaster);
        resolveUser(service, "acme", "alice@acme.com");
        resolveUser(service, "acme", "bob@acme.com");

        TenantContext.set(TenantDetails.builder("acme").build());
        service.invalidateUserCache("acme", "alice@acme.com");

        List<CacheInvalidationEvent> events = broadcaster.getPublishedEvents();
        assertThat(events).hasSize(1);
        assertThat(events.get(0).cacheName()).isEqualTo(CACHE_NAME);
        assertThat(events.get(0).isClearAll()).isFalse();
        assertThat(events.get(0).key()).isEqualTo("acme|alice@acme.com");

        resolveUser(service, "acme", "alice@acme.com");
        resolveUser(service, "acme", "bob@acme.com");
        assertThat(resolutionCount("acme", "alice@acme.com")).isEqualTo(2);
        assertThat(resolutionCount("acme", "bob@acme.com")).isEqualTo(1);
    }

    @Test
    @DisplayName("a sibling instance evicts the same entry when the publisher invalidates a user")
    void siblingInstance_evictsSameEntry() {
        VirtualThreadOptimizedTenantPermissionService instanceA = newService(broadcaster);
        VirtualThreadOptimizedTenantPermissionService instanceB = newService(broadcaster);

        resolveUser(instanceB, "acme", "alice@acme.com");
        resolveUser(instanceB, "acme", "bob@acme.com");

        TenantContext.set(TenantDetails.builder("acme").build());
        instanceA.invalidateUserCache("acme", "alice@acme.com");

        resolveUser(instanceB, "acme", "alice@acme.com");
        resolveUser(instanceB, "acme", "bob@acme.com");

        assertThat(resolutionCount("acme", "alice@acme.com")).isEqualTo(2);
        assertThat(resolutionCount("acme", "bob@acme.com")).isEqualTo(1);
        assertThat(broadcaster.getPublishedEvents()).hasSize(1);
    }

    @Test
    @DisplayName("remote entry events match the cached user email case-insensitively")
    void siblingInstance_matchesEmailCaseInsensitively() {
        VirtualThreadOptimizedTenantPermissionService instanceA = newService(broadcaster);
        VirtualThreadOptimizedTenantPermissionService instanceB = newService(broadcaster);

        resolveUser(instanceB, "acme", "alice@acme.com");

        TenantContext.set(TenantDetails.builder("acme").build());
        instanceA.invalidateUserCache("acme", "ALICE@ACME.COM");

        assertThat(broadcaster.getPublishedEvents()).hasSize(1);
        assertThat(broadcaster.getPublishedEvents().get(0).key()).isEqualTo("acme|ALICE@ACME.COM");

        resolveUser(instanceB, "acme", "alice@acme.com");
        assertThat(resolutionCount("acme", "alice@acme.com")).isEqualTo(2);
    }

    @Test
    @DisplayName("invalidateTenantCache publishes a tenant prefix so a sibling evicts only that tenant")
    void invalidateTenantCache_publishesTenantPrefixAndEvictsOnlyThatTenantOnSibling() {
        VirtualThreadOptimizedTenantPermissionService instanceA = newService(broadcaster);
        VirtualThreadOptimizedTenantPermissionService instanceB = newService(broadcaster);

        resolveUser(instanceB, "acme", "alice@acme.com");
        resolveUser(instanceB, "umbrella", "bob@umbrella.com");

        TenantContext.set(TenantDetails.builder("acme").build());
        instanceA.invalidateTenantCache("acme");

        List<CacheInvalidationPrefixEvent> prefixEvents = broadcaster.getPublishedPrefixEvents();
        assertThat(prefixEvents).hasSize(1);
        assertThat(prefixEvents.get(0).cacheName()).isEqualTo(CACHE_NAME);
        assertThat(prefixEvents.get(0).keyPrefix()).isEqualTo("acme|");
        assertThat(broadcaster.getPublishedEvents())
                .as("a tenant-scoped eviction must not ask every instance to clear every tenant")
                .isEmpty();

        resolveUser(instanceB, "acme", "alice@acme.com");
        resolveUser(instanceB, "umbrella", "bob@umbrella.com");
        assertThat(resolutionCount("acme", "alice@acme.com")).isEqualTo(2);
        assertThat(resolutionCount("umbrella", "bob@umbrella.com"))
                .as("another tenant's cached entries must survive")
                .isEqualTo(1);
    }

    @Test
    @DisplayName("a listener that predates prefix events still evicts the affected entries via a clear fallback")
    void legacyListener_degradesPrefixEventToFullClear() {
        List<CacheInvalidationEvent> legacyEvents = new ArrayList<>();
        CacheInvalidationListener legacy = legacyEvents::add;

        legacy.onPrefixInvalidation(CacheInvalidationPrefixEvent.prefix(CACHE_NAME, "acme|"));

        assertThat(legacyEvents).hasSize(1);
        assertThat(legacyEvents.get(0).cacheName()).isEqualTo(CACHE_NAME);
        assertThat(legacyEvents.get(0).isClearAll()).isTrue();
    }

    @Test
    @DisplayName("clearCache publishes a full clear event")
    void clearCache_publishesFullClear() {
        VirtualThreadOptimizedTenantPermissionService service = newService(broadcaster);
        resolveUser(service, "acme", "alice@acme.com");

        service.clearCache();

        List<CacheInvalidationEvent> events = broadcaster.getPublishedEvents();
        assertThat(events).hasSize(1);
        assertThat(events.get(0).cacheName()).isEqualTo(CACHE_NAME);
        assertThat(events.get(0).isClearAll()).isTrue();

        resolveUser(service, "acme", "alice@acme.com");
        assertThat(resolutionCount("acme", "alice@acme.com")).isEqualTo(2);
    }

    @Test
    @DisplayName("applying a remote event never publishes another event")
    void listener_doesNotRepublish() {
        VirtualThreadOptimizedTenantPermissionService service = newService(broadcaster);
        resolveUser(service, "acme", "alice@acme.com");

        broadcaster.publish(CacheInvalidationEvent.entry(CACHE_NAME, "acme|alice@acme.com"));

        assertThat(broadcaster.getPublishedEvents()).hasSize(1);
        resolveUser(service, "acme", "alice@acme.com");
        assertThat(resolutionCount("acme", "alice@acme.com")).isEqualTo(2);
        assertThat(broadcaster.getPublishedEvents()).hasSize(1);
    }

    @Test
    @DisplayName("an event for a different cache is ignored")
    void eventForDifferentCache_isIgnored() {
        VirtualThreadOptimizedTenantPermissionService service = newService(broadcaster);
        resolveUser(service, "acme", "alice@acme.com");

        broadcaster.publish(CacheInvalidationEvent.clear("tenantPermissionEvaluation"));

        resolveUser(service, "acme", "alice@acme.com");
        assertThat(resolutionCount("acme", "alice@acme.com")).isEqualTo(1);
    }

    @Test
    @DisplayName("a null broadcaster falls back to local-only eviction")
    void nullBroadcaster_evictsLocally() {
        VirtualThreadOptimizedTenantPermissionService service = newService(null);
        resolveUser(service, "acme", "alice@acme.com");

        TenantContext.set(TenantDetails.builder("acme").build());
        assertThatCode(() -> service.invalidateUserCache("acme", "alice@acme.com"))
                .doesNotThrowAnyException();
        assertThatCode(() -> service.invalidateTenantCache("acme"))
                .doesNotThrowAnyException();

        resolveUser(service, "acme", "alice@acme.com");
        assertThat(resolutionCount("acme", "alice@acme.com")).isEqualTo(2);
    }

    @Test
    @DisplayName("a broadcaster that throws does not fail the invalidation or the permission write")
    void throwingBroadcaster_doesNotFailWrite() {
        CacheInvalidationBroadcaster failing = mock(CacheInvalidationBroadcaster.class);
        doThrow(new RuntimeException("transport down")).when(failing).publish(any());
        doThrow(new RuntimeException("transport down")).when(failing).publishPrefix(anyString(), anyString());
        VirtualThreadOptimizedTenantPermissionService service = newService(failing);
        resolveUser(service, "acme", "alice@acme.com");

        TenantContext.set(TenantDetails.builder("acme").build());
        assertThatCode(() -> service.invalidateUserCache("acme", "alice@acme.com"))
                .doesNotThrowAnyException();

        resolveUser(service, "acme", "alice@acme.com");
        assertThat(resolutionCount("acme", "alice@acme.com")).isEqualTo(2);

        TenantContext.set(TenantDetails.builder("acme").build());
        assertThatCode(() -> service.clearPermissions("acme")).doesNotThrowAnyException();

        resolveUser(service, "acme", "alice@acme.com");
        assertThat(resolutionCount("acme", "alice@acme.com")).isEqualTo(3);
    }

    @Test
    @DisplayName("a non-Caffeine cache cannot be scanned, so it is cleared and a full clear is published")
    void nonCaffeineCache_publishesFullClear() {
        Cache customCache = new ConcurrentMapCache("custom-user-cache");
        VirtualThreadOptimizedTenantPermissionService service = new VirtualThreadOptimizedTenantPermissionService(
                datastoreHelper, roleResolver, emptyRoleProvider(), customCache,
                new DefaultSystemDefaultPermissionRegistry(), null, broadcaster);
        resolveUser(service, "acme", "alice@acme.com");
        assertThat(customCache.get("acme|alice@acme.com")).isNotNull();

        TenantContext.set(TenantDetails.builder("acme").build());
        service.invalidateUserCache("acme", "alice@acme.com");

        List<CacheInvalidationEvent> events = broadcaster.getPublishedEvents();
        assertThat(events).hasSize(1);
        assertThat(events.get(0).cacheName()).isEqualTo("custom-user-cache");
        assertThat(events.get(0).isClearAll()).isTrue();
        assertThat(customCache.get("acme|alice@acme.com")).isNull();
    }
}

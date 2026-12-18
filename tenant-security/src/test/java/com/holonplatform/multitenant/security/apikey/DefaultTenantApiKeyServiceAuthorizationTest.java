package com.holonplatform.multitenant.security.apikey;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.permissions.TenantPermissionService;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;
import com.holonplatform.multitenant.permissions.exception.PermissionDeniedException;
import com.holonplatform.multitenant.permissions.internal.PermissionAspect;
import com.holonplatform.multitenant.security.testing.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Verifies that API-key management operations are guarded by
 * {@code @RequiresPermission({"API_KEY_MANAGE", "ADMIN"})} while authentication and last-used
 * tracking stay callable without a user permission context (the filter path).
 */
class DefaultTenantApiKeyServiceAuthorizationTest {

    private static final String TENANT = "acme";

    private MutableClock clock;
    private InMemoryTenantApiKeyStore store;
    private DefaultTenantApiKeyService service;
    private TenantPermissionService permissionService;
    private TenantApiKeyService guardedService;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        // Key management is tenant-scoped; the guard under test is the permission gate, so the
        // tenant scope must be satisfied for the permission check to be reached at all.
        TenantContext.set(TenantDetails.builder(TENANT).build());
        clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        store = new InMemoryTenantApiKeyStore();
        service = new DefaultTenantApiKeyService(store, clock, event -> { });

        permissionService = mock(TenantPermissionService.class);
        when(permissionService.currentUserHasPermission(anyString())).thenReturn(false);

        AspectJProxyFactory factory = new AspectJProxyFactory(service);
        factory.addAspect(new PermissionAspect(permissionService));
        guardedService = factory.getProxy();
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("management methods are annotated with API_KEY_MANAGE or ADMIN")
    void managementMethodsCarryRequiresPermission() {
        List<String> guarded = List.of("create", "rotate", "revoke", "list", "find");
        List<String> unguarded = List.of("authenticate", "touchLastUsed");

        for (String method : guarded) {
            var candidates = Arrays.stream(DefaultTenantApiKeyService.class.getMethods())
                    .filter(m -> m.getName().equals(method))
                    .toList();
            assertThat(candidates).as(method + " must exist").isNotEmpty();
            for (var m : candidates) {
                RequiresPermission ann = m.getAnnotation(RequiresPermission.class);
                assertThat(ann).as(method + " must be guarded").isNotNull();
                assertThat(ann.value()).contains("API_KEY_MANAGE", "ADMIN");
            }
        }
        for (String method : unguarded) {
            var candidates = Arrays.stream(DefaultTenantApiKeyService.class.getMethods())
                    .filter(m -> m.getName().equals(method))
                    .toList();
            assertThat(candidates).as(method + " must exist").isNotEmpty();
            for (var m : candidates) {
                assertThat(m.getAnnotation(RequiresPermission.class))
                        .as(method + " must not be permission-guarded").isNull();
            }
        }
    }

    @Test
    @DisplayName("creating a key is denied without permission")
    void createIsDeniedWithoutPermission() {
        assertThatExceptionOfType(PermissionDeniedException.class)
                .isThrownBy(() -> guardedService.create(TENANT, "Bot", "bot", Set.of("A"), null));
        assertThat(store.findByTenant(TENANT)).isEmpty();
    }

    @Test
    @DisplayName("managing keys is allowed with API_KEY_MANAGE or ADMIN")
    void managementAllowedWithManagePermission() {
        when(permissionService.currentUserHasPermission("API_KEY_MANAGE")).thenReturn(true);

        ApiKeyCreated created = guardedService.create(TENANT, "Bot", "bot", Set.of("A"), null);
        assertThat(guardedService.list(TENANT)).hasSize(1);
        assertThat(guardedService.find(TENANT, created.prefix())).isPresent();
        ApiKeyCreated rotated = guardedService.rotate(TENANT, created.prefix());
        assertThat(rotated.prefix()).isNotBlank();
        assertThat(guardedService.revoke(TENANT, rotated.prefix())).isTrue();
    }

    @Test
    @DisplayName("authentication and last-used tracking remain ungated for the request filter")
    void authenticationPathIsUngated() {
        // Create the key directly (bypassing the proxy) as a system/bootstrap operation would.
        ApiKeyCreated created = service.create(TENANT, "Bot", "bot", Set.of("A"), null);
        ApiKeyToken.Parsed parsed = ApiKeyToken.parse(created.token()).orElseThrow();

        assertThat(guardedService.authenticate(TENANT, parsed.prefix(), parsed.secret(), clock.instant()))
                .isPresent();
        assertThatCode(() -> guardedService.touchLastUsed(TENANT, created.prefix()))
                .doesNotThrowAnyException();
    }
}

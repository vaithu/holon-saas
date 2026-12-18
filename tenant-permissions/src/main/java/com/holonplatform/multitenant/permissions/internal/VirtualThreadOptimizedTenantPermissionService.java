package com.holonplatform.multitenant.permissions.internal;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.stats.CacheStats;
import com.holonplatform.auth.AuthContext;
import com.holonplatform.multitenant.PermissionBearingPrincipal;
import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantUserRoleResolver;
import com.holonplatform.multitenant.TenantUserRoleResolver.ResolvedTenantUserRole;
import com.holonplatform.multitenant.cache.CacheInvalidationBroadcaster;
import com.holonplatform.multitenant.cache.CacheInvalidationEvent;
import com.holonplatform.multitenant.cache.CacheInvalidationListener;
import com.holonplatform.multitenant.cache.CacheInvalidationPrefixEvent;
import com.holonplatform.multitenant.permissions.RolePermissions;
import com.holonplatform.multitenant.permissions.TenantPermissionService;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;
import com.holonplatform.multitenant.permissions.audit.AuditActors;
import com.holonplatform.multitenant.permissions.audit.TenantAccessChangeEvent;
import com.holonplatform.multitenant.permissions.audit.TenantAccessChangeType;
import com.holonplatform.multitenant.permissions.view.SystemDefaultPermissionRegistry;
import com.holonplatform.multitenant.permissions.view.SystemRole;
import com.holonplatform.multitenant.permissions.view.TenantRoleManagementService;
import com.holonplatform.multitenant.permissions.view.internal.DefaultSystemDefaultPermissionRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.cache.Cache;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Database-backed {@link TenantPermissionService} with Virtual Thread-optimized caching.
 *
 * <h2>Caching Strategy (Virtual Thread Optimized)</h2>
 * <p>Instead of using ThreadLocal (which accumulates memory with millions of VTs),
 * this implementation uses Caffeine cache with time-based expiry:</p>
 * <ul>
 *   <li><strong>Request-scoped caching:</strong> Caffeine cache with 30-second TTL</li>
 *   <li><strong>Memory bound:</strong> Maximum 10,000 user entries (configurable)</li>
 *   <li><strong>Auto-cleanup:</strong> Expired entries removed by scheduler</li>
 *   <li><strong>Virtual Thread safe:</strong> No ThreadLocal memory leaks</li>
 * </ul>
 *
 * <h2>Unified key format — bridging the view/action permission matrix</h2>
 * <p>This module exposes two ways to describe a permission: a flat, opaque key
 * (e.g. {@code "VIEW_FINANCIALS"}, granted/revoked via {@link #setPermissions}) and a
 * {@code viewId}/{@code action} pair managed through
 * {@link com.holonplatform.multitenant.permissions.view.TenantRoleManagementService} (the
 * per-tenant, per-role permission matrix backing {@code @SecuredView} /
 * {@code TenantViewAccessChecker} / {@code UIPermissionHelper}). The bridging rule is applied
 * consistently by <strong>both</strong> {@link #currentUserHasPermission(String)} and
 * {@link #hasPermission(String, String, String)}:</p>
 * <ul>
 *   <li>a permission string of the form {@code "viewId:ACTION"} is delegated to
 *       {@code TenantRoleManagementService.isActionPermitted(...)} for the resolved role (so
 *       {@code @RequiresPermission("customer-details:CREATE")} enforces exactly the same decision
 *       as the permission matrix UI);</li>
 *   <li>keys with no colon use the flat role→permission store, honouring the {@code "*"} wildcard;</li>
 *   <li>when no {@code TenantRoleManagementService} bean is available, a colon key falls back to the
 *       flat store with a warning.</li>
 * </ul>
 *
 * <h2>Authorization of the write surface</h2>
 * <p>Mutators are guarded with {@code @RequiresPermission("PERMISSION_MANAGE")} and validate the
 * caller-supplied tenant id via {@link TenantContext#requireMatchingTenant(String)}. Seeding runs
 * under {@link com.holonplatform.multitenant.permissions.SystemPermissionContext}, never as a
 * silent "no authentication" bypass.</p>
 */
@Service
@ConditionalOnBean(TenantPermissionDatastoreHelper.class)
public class VirtualThreadOptimizedTenantPermissionService implements TenantPermissionService {

    private static final Logger log = LoggerFactory.getLogger(
            VirtualThreadOptimizedTenantPermissionService.class);

    private final TenantPermissionDatastoreHelper datastoreHelper;
    private final TenantUserRoleResolver tenantUserRoleResolver;
    private final ObjectProvider<TenantRoleManagementService> roleManagementServiceProvider;
    private final SystemDefaultPermissionRegistry defaultPermissionRegistry;
    /** Null in unit tests / legacy wiring: access-change events are simply not published then. */
    private final ApplicationEventPublisher eventPublisher;
    /** Null when no cluster channel is configured: evictions stay local to this instance. */
    private final CacheInvalidationBroadcaster invalidationBroadcaster;

    // ── Virtual Thread-optimized user cache ────────────────────────────────────

    /** Name of {@link #userResolutionCache}, for logging/metrics correlation. */
    public static final String CACHE_NAME = "tenantUserResolution";

    /**
     * Request-scoped user resolution cache optimized for Virtual Threads, exposed through
     * Spring's {@link Cache} abstraction instead of a raw Caffeine-typed field.
     *
     * Instead of ThreadLocal (memory accumulation with millions of VTs),
     * this defaults to a Caffeine-backed {@link Cache} with automatic expiry:
     * - Expires after 30 seconds (typical request duration)
     * - Bounded to 10,000 entries (prevents unbounded growth)
     * - Auto-cleanup via internal scheduler
     *
     * Key format: "{tenantId}|{email}"
     * Value: Resolved role information for permission checking
     */
    private final Cache userResolutionCache;

    public VirtualThreadOptimizedTenantPermissionService(
            TenantPermissionDatastoreHelper datastoreHelper,
            TenantUserRoleResolver tenantUserRoleResolver,
            ObjectProvider<TenantRoleManagementService> roleManagementServiceProvider) {
        this(datastoreHelper, tenantUserRoleResolver, roleManagementServiceProvider,
                defaultUserResolutionCache(), new DefaultSystemDefaultPermissionRegistry(), null);
    }

    /**
     * Creates a new service backed by the given {@link Cache} instead of the default
     * per-JVM Caffeine cache.
     */
    public VirtualThreadOptimizedTenantPermissionService(
            TenantPermissionDatastoreHelper datastoreHelper,
            TenantUserRoleResolver tenantUserRoleResolver,
            ObjectProvider<TenantRoleManagementService> roleManagementServiceProvider,
            Cache userResolutionCache) {
        this(datastoreHelper, tenantUserRoleResolver, roleManagementServiceProvider,
                userResolutionCache, new DefaultSystemDefaultPermissionRegistry(), null);
    }

    /**
     * Creates a new service with an explicit system-default registry and the default cache.
     */
    public VirtualThreadOptimizedTenantPermissionService(
            TenantPermissionDatastoreHelper datastoreHelper,
            TenantUserRoleResolver tenantUserRoleResolver,
            ObjectProvider<TenantRoleManagementService> roleManagementServiceProvider,
            SystemDefaultPermissionRegistry defaultPermissionRegistry) {
        this(datastoreHelper, tenantUserRoleResolver, roleManagementServiceProvider,
                defaultUserResolutionCache(), defaultPermissionRegistry, null);
    }

    /**
     * Creates a new service that publishes access-change events through the supplied
     * {@link ApplicationEventPublisher} (used by auto-configuration so permission changes can be
     * audited).
     */
    public VirtualThreadOptimizedTenantPermissionService(
            TenantPermissionDatastoreHelper datastoreHelper,
            TenantUserRoleResolver tenantUserRoleResolver,
            ObjectProvider<TenantRoleManagementService> roleManagementServiceProvider,
            SystemDefaultPermissionRegistry defaultPermissionRegistry,
            ApplicationEventPublisher eventPublisher) {
        this(datastoreHelper, tenantUserRoleResolver, roleManagementServiceProvider,
                defaultUserResolutionCache(), defaultPermissionRegistry, eventPublisher);
    }

    /**
     * Creates a new service with an explicit cache and system-default registry (used by
     * auto-configuration so seeding follows the application's registered defaults).
     */
    public VirtualThreadOptimizedTenantPermissionService(
            TenantPermissionDatastoreHelper datastoreHelper,
            TenantUserRoleResolver tenantUserRoleResolver,
            ObjectProvider<TenantRoleManagementService> roleManagementServiceProvider,
            Cache userResolutionCache,
            SystemDefaultPermissionRegistry defaultPermissionRegistry) {
        this(datastoreHelper, tenantUserRoleResolver, roleManagementServiceProvider,
                userResolutionCache, defaultPermissionRegistry, null);
    }

    /**
     * Creates a new service with the default cache that also publishes cache invalidations
     * through the supplied {@link CacheInvalidationBroadcaster} so sibling instances evict the
     * same entries.
     *
     * @param invalidationBroadcaster the cluster invalidation channel, or {@code null} to keep
     *                                evictions local to this instance
     */
    public VirtualThreadOptimizedTenantPermissionService(
            TenantPermissionDatastoreHelper datastoreHelper,
            TenantUserRoleResolver tenantUserRoleResolver,
            ObjectProvider<TenantRoleManagementService> roleManagementServiceProvider,
            SystemDefaultPermissionRegistry defaultPermissionRegistry,
            ApplicationEventPublisher eventPublisher,
            CacheInvalidationBroadcaster invalidationBroadcaster) {
        this(datastoreHelper, tenantUserRoleResolver, roleManagementServiceProvider,
                defaultUserResolutionCache(), defaultPermissionRegistry, eventPublisher,
                invalidationBroadcaster);
    }

    /**
     * Creates a new service with an explicit cache, system-default registry and event publisher.
     */
    public VirtualThreadOptimizedTenantPermissionService(
            TenantPermissionDatastoreHelper datastoreHelper,
            TenantUserRoleResolver tenantUserRoleResolver,
            ObjectProvider<TenantRoleManagementService> roleManagementServiceProvider,
            Cache userResolutionCache,
            SystemDefaultPermissionRegistry defaultPermissionRegistry,
            ApplicationEventPublisher eventPublisher) {
        this(datastoreHelper, tenantUserRoleResolver, roleManagementServiceProvider,
                userResolutionCache, defaultPermissionRegistry, eventPublisher, null);
    }

    /**
     * Creates a new service with an explicit cache, system-default registry, event publisher and
     * optional cluster cache-invalidation broadcaster.
     *
     * <p>When a broadcaster is supplied, every local eviction is published as a
     * {@link CacheInvalidationEvent} and a listener is registered so evictions performed by
     * sibling instances are applied to this cache too. When it is {@code null} evictions stay
     * local-only, which is the correct behaviour for unit tests and single-JVM wiring without a
     * shared channel bean.
     */
    public VirtualThreadOptimizedTenantPermissionService(
            TenantPermissionDatastoreHelper datastoreHelper,
            TenantUserRoleResolver tenantUserRoleResolver,
            ObjectProvider<TenantRoleManagementService> roleManagementServiceProvider,
            Cache userResolutionCache,
            SystemDefaultPermissionRegistry defaultPermissionRegistry,
            ApplicationEventPublisher eventPublisher,
            CacheInvalidationBroadcaster invalidationBroadcaster) {
        this.datastoreHelper = Objects.requireNonNull(datastoreHelper, "datastoreHelper must not be null");
        this.tenantUserRoleResolver = Objects.requireNonNull(tenantUserRoleResolver, "tenantUserRoleResolver must not be null");
        this.roleManagementServiceProvider = Objects.requireNonNull(
                roleManagementServiceProvider, "roleManagementServiceProvider must not be null");
        this.userResolutionCache = Objects.requireNonNull(userResolutionCache, "userResolutionCache must not be null");
        this.defaultPermissionRegistry = Objects.requireNonNull(defaultPermissionRegistry,
                "defaultPermissionRegistry must not be null");
        this.eventPublisher = eventPublisher;
        this.invalidationBroadcaster = invalidationBroadcaster;
        if (invalidationBroadcaster != null) {
            try {
                invalidationBroadcaster.addListener(new CacheInvalidationListener() {
                    @Override
                    public void onInvalidation(CacheInvalidationEvent event) {
                        onRemoteInvalidation(event);
                    }

                    @Override
                    public void onPrefixInvalidation(CacheInvalidationPrefixEvent event) {
                        onRemotePrefixInvalidation(event);
                    }
                });
            } catch (RuntimeException e) {
                // Best-effort: a cache-coherence failure must not prevent the permission service
                // from starting; the cache TTL remains the bound on sibling staleness.
                log.warn("Could not register cache-invalidation listener for '{}': {}",
                        userResolutionCache.getName(), e.getMessage());
            }
        }
        log.info("Initialized VirtualThreadOptimizedTenantPermissionService with cache '{}'",
                userResolutionCache.getName());
    }

    private static Cache defaultUserResolutionCache() {
        return new CaffeineCache(CACHE_NAME, Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofSeconds(30))  // Auto-cleanup for VT longevity
                .maximumSize(10_000)                       // Bounded memory
                .recordStats()                             // Enable monitoring
                .build());
    }

    // ── Query ────────────────────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public boolean currentUserHasPermission(String permission) {
        if (permission == null) {
            // Fail closed: an absent permission key must never authorize anything.
            return false;
        }

        // Machine principals (API keys / service accounts) have no tenant_users membership, so
        // role resolution would always deny them. Authorize them solely from the grants carried
        // on the principal. Do not fall through to role resolution on a miss: that would let a
        // service-account name which happens to match a member's email inherit that member's
        // role permissions, exceeding the key's declared scope set.
        Optional<PermissionBearingPrincipal> permissionBearingPrincipal = currentPermissionBearingPrincipal();
        if (permissionBearingPrincipal.isPresent()) {
            return hasGrantedPermission(permissionBearingPrincipal.get(), permission);
        }

        String[] bridged = splitViewAction(permission);
        if (bridged != null) {
            TenantRoleManagementService roleManagementService = roleManagementServiceProvider.getIfAvailable();
            if (roleManagementService != null) {
                log.trace("Delegating view/action permission '{}' to TenantRoleManagementService", permission);
                return roleManagementService.currentUserCanPerformAction(bridged[0], bridged[1]);
            }
            log.warn("Permission '{}' looks like a 'viewId:ACTION' key, but no "
                    + "TenantRoleManagementService bean is available — falling back to the flat "
                    + "permission store, where it is very unlikely to have been explicitly granted.",
                    permission);
        }
        return TenantContext.get()
                .flatMap(tenant -> resolveCurrentTenantUser(tenant.tenantId()))
                .map(role -> hasPermission(role, permission))
                .orElse(false);
    }

    /**
     * Resolves the permission-bearing principal of the current Spring Security authentication,
     * when the principal implements {@link PermissionBearingPrincipal}.
     *
     * <p>Reads Spring Security's {@code SecurityContextHolder} directly instead of Holon's
     * {@code AuthContext} because the API-key authentication filter (and Spring Security
     * generally) installs the standard authentication there, while Holon's wrapper does not
     * expose the underlying principal object through its interface.
     */
    private static Optional<PermissionBearingPrincipal> currentPermissionBearingPrincipal() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            return Optional.empty();
        }
        return authentication.getPrincipal() instanceof PermissionBearingPrincipal principal
                ? Optional.of(principal)
                : Optional.empty();
    }

    /**
     * Checks a principal's own grants using the same semantics as the flat role store: an exact
     * permission match or the {@code "*"} wildcard. Fails closed when the grant set is null/empty.
     */
    private static boolean hasGrantedPermission(PermissionBearingPrincipal principal, String permission) {
        Set<String> granted = principal.grantedPermissions();
        if (granted == null || granted.isEmpty()) {
            return false;
        }
        return granted.contains(permission) || granted.contains("*");
    }

    @Override
    @Transactional(readOnly = true)
    public Set<String> getPermissions(String tenantId, String roleName) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(roleName, "roleName must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        return datastoreHelper.findByTenantIdAndRoleName(tenantId, roleName)
                .stream()
                .map(PermissionEntity::getPermission)
                .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasPermission(String tenantId, String roleName, String permission) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(roleName, "roleName must not be null");
        Objects.requireNonNull(permission, "permission must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        String[] bridged = splitViewAction(permission);
        if (bridged != null) {
            TenantRoleManagementService roleManagementService = roleManagementServiceProvider.getIfAvailable();
            if (roleManagementService != null) {
                return roleManagementService.isActionPermitted(tenantId, roleName, bridged[0], bridged[1]);
            }
            log.warn("Permission '{}' looks like a 'viewId:ACTION' key, but no "
                    + "TenantRoleManagementService bean is available — falling back to the flat store.", permission);
        }

        return datastoreHelper.findByTenantIdAndRoleNameAndPermission(tenantId, roleName, "*").isPresent()
                || datastoreHelper.findByTenantIdAndRoleNameAndPermission(tenantId, roleName, permission).isPresent();
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, Set<String>> getAllPermissions(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        return datastoreHelper.findByTenantId(tenantId)
                .stream()
                .collect(Collectors.groupingBy(
                        PermissionEntity::getRoleName,
                        Collectors.mapping(PermissionEntity::getPermission, Collectors.toUnmodifiableSet())));
    }

    @Override
    @Transactional(readOnly = true)
    public List<RolePermissions> listRolePermissions(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        return getAllPermissions(tenantId).entrySet().stream()
                .map(e -> new RolePermissions(tenantId, e.getKey(), e.getValue()))
                .collect(Collectors.toUnmodifiableList());
    }

    /**
     * Returns {@code [viewId, action]} when {@code permission} has the {@code "viewId:ACTION"}
     * shape, otherwise {@code null}. Shared by every permission-check entry point so the bridge
     * behaves identically everywhere.
     */
    private static String[] splitViewAction(String permission) {
        if (permission == null) {
            return null;
        }
        int separator = permission.indexOf(':');
        if (separator > 0 && separator < permission.length() - 1) {
            return new String[] { permission.substring(0, separator), permission.substring(separator + 1) };
        }
        return null;
    }

    // ── Virtual Thread-optimized user resolution ────────────────────────────────

    /**
     * Resolves the current authenticated user's role information with Caffeine caching.
     * Eliminates repeated database queries within a 30-second window.
     *
     * @param tenantId the tenant identifier
     * @return the resolved user role information if authenticated
     */
    private Optional<ResolvedTenantUserRole> resolveCurrentTenantUser(String tenantId) {
        return AuthContext.getCurrent()
                .flatMap(auth -> auth.getAuthentication())
                .map(a -> a.getName())  // Typically email in this system
                .flatMap(email -> {
                    String cacheKey = userCacheKey(tenantId, email);

                    // Spring's Cache abstraction handles all caching + cleanup automatically
                    ResolvedTenantUserRole role = userResolutionCache.get(cacheKey,
                            () -> tenantUserRoleResolver.resolve(tenantId, email).orElse(null));

                    return Optional.ofNullable(role);
                });
    }

    /**
     * Checks if the given user role has the specified permission.
     *
     * <p>Checks the user's job-specific role first, falling back to the platform role.
     * Both checks honor the wildcard {@code "*"} permission and the {@code viewId:ACTION}
     * matrix bridge via {@link #hasPermission(String, String, String)}.
     */
    private boolean hasPermission(ResolvedTenantUserRole role, String permission) {
        if (role.jobRole() != null && hasPermission(role.tenantId(), role.jobRole(), permission)) {
            return true;
        }
        return hasPermission(role.tenantId(), role.platformRole(), permission);
    }

    // ── Cache invalidation ───────────────────────────────────────────────────────

    @Override
    public void invalidateUserCache(String tenantId, String email) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(email, "email must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        boolean evictedPrecisely = evictUserEntries(tenantId, email);
        if (!evictedPrecisely) {
            userResolutionCache.clear();
        }
        // A precisely-evicted entry is published with the cache's own key format
        // ("tenantId|email"). A non-Caffeine cache cannot be scanned, so it was cleared above
        // and the event mirrors that with a full clear.
        publishInvalidation(evictedPrecisely
                ? CacheInvalidationEvent.entry(userResolutionCache.getName(), userCacheKey(tenantId, email))
                : CacheInvalidationEvent.clear(userResolutionCache.getName()));
    }

    @Override
    public void invalidateTenantCache(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        boolean evictedPrecisely = evictTenantEntries(tenantId);
        if (!evictedPrecisely) {
            userResolutionCache.clear();
        }
        // A tenant-wide eviction covers every user cached for that tenant, including users
        // resolved only on sibling instances. Publish the tenant prefix so siblings evict only
        // this tenant's entries; a listener that predates prefix events degrades to a full clear.
        publishPrefixInvalidation(userResolutionCache.getName(), tenantPrefix(tenantId));
    }

    /** Cache key format shared by the read path and both invalidation paths. */
    private static String userCacheKey(String tenantId, String email) {
        return tenantId + "|" + email;
    }

    /**
     * Evicts every cached entry for the given tenant/user, matching the email
     * case-insensitively because the cached key uses the authentication name as supplied.
     *
     * @return {@code true} when the cache is Caffeine-backed and the eviction was precise;
     *         {@code false} when the caller must fall back to a full clear
     */
    private boolean evictUserEntries(String tenantId, String email) {
        String prefix = tenantId + "|";
        return nativeCaffeineCache()
                .map(nativeCache -> {
                    nativeCache.asMap().keySet().stream()
                            .filter(key -> key instanceof String s
                                    && s.startsWith(prefix)
                                    && s.substring(prefix.length()).equalsIgnoreCase(email))
                            .collect(Collectors.toList())
                            .forEach(nativeCache::invalidate);
                    return true;
                })
                .orElse(false);
    }

    private static String tenantPrefix(String tenantId) {
        return tenantId + "|";
    }

    private boolean evictTenantEntries(String tenantId) {
        return evictEntriesWithPrefix(tenantPrefix(tenantId));
    }

    private boolean evictEntriesWithPrefix(String prefix) {
        return nativeCaffeineCache()
                .map(nativeCache -> {
                    nativeCache.asMap().keySet().stream()
                            .filter(key -> key instanceof String s && s.startsWith(prefix))
                            .collect(Collectors.toList())
                            .forEach(nativeCache::invalidate);
                    return true;
                })
                .orElse(false);
    }

    private void publishInvalidation(CacheInvalidationEvent event) {
        if (invalidationBroadcaster == null) {
            return;
        }
        try {
            invalidationBroadcaster.publish(event);
        } catch (RuntimeException e) {
            // Best-effort by contract: the local entry is already evicted and a broken transport
            // must never fail the permission write that triggered the eviction.
            log.warn("Failed to publish cache invalidation for '{}' key '{}': {}",
                    event.cacheName(), event.key(), e.getMessage(), e);
        }
    }

    private void publishPrefixInvalidation(String cacheName, String keyPrefix) {
        if (invalidationBroadcaster == null) {
            return;
        }
        try {
            invalidationBroadcaster.publishPrefix(cacheName, keyPrefix);
        } catch (RuntimeException e) {
            // Best-effort by contract: the local entries are already evicted and a broken
            // transport must never fail the permission write that triggered the eviction.
            log.warn("Failed to publish prefix cache invalidation for '{}' prefix '{}': {}",
                    cacheName, keyPrefix, e.getMessage(), e);
        }
    }

    /**
     * Applies a prefix-scoped invalidation from another instance to this instance's cache.
     *
     * <p>A non-Caffeine cache cannot be scanned, so the only stale-free fallback is a full clear.
     */
    private void onRemotePrefixInvalidation(CacheInvalidationPrefixEvent event) {
        if (!userResolutionCache.getName().equals(event.cacheName())) {
            return;
        }
        try {
            String prefix = event.keyPrefix();
            if (prefix == null || prefix.isEmpty() || !evictEntriesWithPrefix(prefix)) {
                userResolutionCache.clear();
            }
        } catch (RuntimeException e) {
            log.warn("Failed to apply remote cache invalidation for '{}' prefix '{}': {}",
                    event.cacheName(), event.keyPrefix(), e.getMessage(), e);
        }
    }

    /**
     * Applies an invalidation from another instance to this instance's cache.
     *
     * <p>Deliberately never publishes: re-publishing would echo the event back into the
     * cluster and back to this listener indefinitely. Runs on the transport callback thread,
     * where no tenant is bound, so it does not call {@code TenantContext.requireMatchingTenant}.
     */
    private void onRemoteInvalidation(CacheInvalidationEvent event) {
        if (!userResolutionCache.getName().equals(event.cacheName())) {
            return;
        }
        try {
            if (event.isClearAll()) {
                userResolutionCache.clear();
                return;
            }
            String key = event.key();
            int separator = key.lastIndexOf('|');
            if (separator <= 0 || separator == key.length() - 1) {
                // Not a key shape this cache writes; a full clear is the only stale-free fallback.
                userResolutionCache.clear();
                return;
            }
            String tenantId = key.substring(0, separator);
            String email = key.substring(separator + 1);
            if (!evictUserEntries(tenantId, email)) {
                userResolutionCache.clear();
            }
        } catch (RuntimeException e) {
            log.warn("Failed to apply remote cache invalidation for '{}' key '{}': {}",
                    event.cacheName(), event.key(), e.getMessage(), e);
        }
    }

    // ── Monitoring & Metrics ─────────────────────────────────────────────────────

    /**
     * Returns cache statistics for monitoring, when {@link #userResolutionCache} is
     * Caffeine-backed (the default). Returns {@link CacheStats#empty()} for any other
     * {@link Cache} implementation.
     */
    public CacheStats getCacheStats() {
        return nativeCaffeineCache()
                .map(com.github.benmanes.caffeine.cache.Cache::stats)
                .orElseGet(CacheStats::empty);
    }

    /**
     * Logs cache statistics for debugging.
     */
    public void logCacheStats() {
        CacheStats stats = getCacheStats();
        log.info("User resolution cache stats - Hit rate: {}, Eviction count: {}, Load failures: {}",
                String.format("%.2f%%", stats.hitRate() * 100),
                stats.evictionCount(),
                stats.loadFailureCount());
    }

    /**
     * Clears all cached entries (for testing or emergency cleanup).
     * With Caffeine, this is optional since entries auto-expire.
     */
    public void clearCache() {
        userResolutionCache.clear();
        publishInvalidation(CacheInvalidationEvent.clear(userResolutionCache.getName()));
        log.debug("User resolution cache cleared");
    }

    /**
     * Unwraps {@link #userResolutionCache} to the underlying Caffeine
     * {@link com.github.benmanes.caffeine.cache.Cache}, when it is a {@link CaffeineCache}.
     */
    private Optional<com.github.benmanes.caffeine.cache.Cache<Object, Object>> nativeCaffeineCache() {
        if (userResolutionCache instanceof CaffeineCache caffeineCache) {
            return Optional.of(caffeineCache.getNativeCache());
        }
        return Optional.empty();
    }

    // ── Lifecycle ────────────────────────────────────────────────────────────────

    @Override
    @Transactional
    @RequiresPermission("PERMISSION_MANAGE")
    public void setPermissions(String tenantId, String roleName, Set<String> permissions) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(roleName, "roleName must not be null");
        Objects.requireNonNull(permissions, "permissions must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        // Replace, not add: remove grants that are no longer in the requested set.
        Set<String> existingPermissions = datastoreHelper.findByTenantIdAndRoleName(tenantId, roleName)
                .stream()
                .map(PermissionEntity::getPermission)
                .collect(Collectors.toSet());
        for (String existing : existingPermissions) {
            if (!permissions.contains(existing)) {
                datastoreHelper.deleteByTenantIdAndRoleNameAndPermission(tenantId, roleName, existing);
            }
        }
        for (String permission : permissions) {
            if (!existingPermissions.contains(permission)) {
                datastoreHelper.save(new PermissionEntity(tenantId, roleName, permission));
            }
        }

        invalidateTenantCache(tenantId);
        log.info("Replaced permissions for role '{}' in tenant '{}' with {} grants",
                roleName, tenantId, permissions.size());
        publishAccessChange(tenantId, TenantAccessChangeType.PERMISSIONS_SET, roleName,
                "Replaced permissions for role '" + roleName + "' with " + permissions.size() + " grant(s)");
    }

    @Override
    @Transactional
    @RequiresPermission("PERMISSION_MANAGE")
    public void grantPermissions(String tenantId, String roleName, Set<String> permissions) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(roleName, "roleName must not be null");
        Objects.requireNonNull(permissions, "permissions must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        for (String permission : permissions) {
            datastoreHelper.findByTenantIdAndRoleNameAndPermission(tenantId, roleName, permission)
                    .orElseGet(() -> datastoreHelper.save(
                            new PermissionEntity(tenantId, roleName, permission)));
        }

        invalidateTenantCache(tenantId);
        log.info("Granted {} permissions to role '{}' in tenant '{}'",
                permissions.size(), roleName, tenantId);
        publishAccessChange(tenantId, TenantAccessChangeType.PERMISSIONS_GRANTED, roleName,
                "Granted permissions " + permissions + " to role '" + roleName + "'");
    }

    @Override
    @Transactional
    @RequiresPermission("PERMISSION_MANAGE")
    public void revokePermissions(String tenantId, String roleName, Set<String> permissions) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(roleName, "roleName must not be null");
        Objects.requireNonNull(permissions, "permissions must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        for (String permission : permissions) {
            datastoreHelper.deleteByTenantIdAndRoleNameAndPermission(tenantId, roleName, permission);
        }

        invalidateTenantCache(tenantId);
        log.info("Revoked {} permissions from role '{}' in tenant '{}'",
                permissions.size(), roleName, tenantId);
        publishAccessChange(tenantId, TenantAccessChangeType.PERMISSIONS_REVOKED, roleName,
                "Revoked permissions " + permissions + " from role '" + roleName + "'");
    }

    @Override
    @Transactional
    @RequiresPermission("PERMISSION_MANAGE")
    public void clearPermissions(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        datastoreHelper.deleteByTenantId(tenantId);
        invalidateTenantCache(tenantId);

        log.info("Cleared all permissions for tenant '{}'", tenantId);
        publishAccessChange(tenantId, TenantAccessChangeType.PERMISSIONS_CLEARED, tenantId,
                "Cleared all permission grants for tenant '" + tenantId + "'");
    }

    @Override
    @Transactional
    @RequiresPermission("PERMISSION_MANAGE")
    public void seedDefaultPermissions(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        Map<String, Set<String>> defaults = defaultGrants();

        int created = 0;
        for (Map.Entry<String, Set<String>> roleEntry : defaults.entrySet()) {
            String roleName = roleEntry.getKey();
            for (String permission : roleEntry.getValue()) {
                if (datastoreHelper.findByTenantIdAndRoleNameAndPermission(tenantId, roleName, permission).isEmpty()) {
                    datastoreHelper.save(new PermissionEntity(tenantId, roleName, permission));
                    created++;
                }
            }
        }

        invalidateTenantCache(tenantId);
        log.info("Seeded default permissions for tenant '{}' ({} new grant(s))", tenantId, created);
        publishAccessChange(tenantId, TenantAccessChangeType.DEFAULT_PERMISSIONS_SEEDED, tenantId,
                "Seeded " + created + " default permission grant(s) for tenant '" + tenantId + "'");
    }

    /**
     * Publishes a {@link TenantAccessChangeEvent} for audit listeners. Event publication is
     * best-effort: a listener failure must not roll back the permission change that already
     * succeeded.
     */
    private void publishAccessChange(String tenantId, TenantAccessChangeType type,
                                     String subject, String detail) {
        if (eventPublisher == null) {
            return;
        }
        try {
            eventPublisher.publishEvent(new TenantAccessChangeEvent(
                    this, tenantId, type, subject, detail, AuditActors.currentActor()));
        } catch (RuntimeException e) {
            log.warn("Failed to publish access-change event {} for tenant '{}'", type, tenantId, e);
        }
    }

    /**
     * Builds the baseline role→permission grants for a new tenant from the
     * {@link SystemDefaultPermissionRegistry}, with the wildcard {@code "*"} guaranteed for
     * {@code ADMIN} and {@code OWNER}.
     */
    private Map<String, Set<String>> defaultGrants() {
        Map<String, Set<String>> grants = new TreeMap<>();
        grants.computeIfAbsent(SystemRole.ADMIN, k -> new LinkedHashSet<>()).add("*");
        grants.computeIfAbsent(SystemRole.OWNER, k -> new LinkedHashSet<>()).add("*");

        Set<String> knownRoles = defaultPermissionRegistry.getKnownSystemRoles();
        if (knownRoles != null) {
            for (String role : knownRoles) {
                if (role == null || role.isBlank()) {
                    continue;
                }
                String normalizedRole = role.toUpperCase(Locale.ROOT).trim();
                Map<String, Set<String>> viewDefaults =
                        defaultPermissionRegistry.getDefaultRolePermissions(normalizedRole);
                if (viewDefaults == null) {
                    continue;
                }
                for (Map.Entry<String, Set<String>> viewEntry : viewDefaults.entrySet()) {
                    String viewId = viewEntry.getKey();
                    Set<String> actions = viewEntry.getValue();
                    if (viewId == null || actions == null || actions.isEmpty()) {
                        continue;
                    }
                    if ("*".equals(viewId)) {
                        // Wildcard view defaults are represented by the flat wildcard "*".
                        grants.computeIfAbsent(normalizedRole, k -> new LinkedHashSet<>()).add("*");
                        continue;
                    }
                    for (String action : actions) {
                        if (action == null || action.isBlank()) {
                            continue;
                        }
                        String normalizedAction = action.toUpperCase(Locale.ROOT).trim();
                        grants.computeIfAbsent(normalizedRole, k -> new LinkedHashSet<>())
                                .add("*".equals(normalizedAction) ? viewId + ":*" : viewId + ":" + normalizedAction);
                    }
                }
            }
        }
        return grants;
    }
}

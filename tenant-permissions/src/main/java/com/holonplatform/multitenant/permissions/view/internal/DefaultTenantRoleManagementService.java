package com.holonplatform.multitenant.permissions.view.internal;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantUserRoleResolver;
import com.holonplatform.multitenant.cache.CacheInvalidationBroadcaster;
import com.holonplatform.multitenant.cache.CacheInvalidationEvent;
import com.holonplatform.multitenant.permissions.internal.TenantCustomRoleEntity;
import com.holonplatform.multitenant.permissions.internal.TenantPermissionOverrideEntity;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;
import com.holonplatform.multitenant.permissions.audit.AuditActors;
import com.holonplatform.multitenant.permissions.audit.TenantAccessChangeEvent;
import com.holonplatform.multitenant.permissions.audit.TenantAccessChangeType;
import com.holonplatform.multitenant.permissions.internal.TenantRoleManagementDatastoreHelper;
import com.holonplatform.multitenant.permissions.view.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.Cache;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Default implementation of {@link TenantRoleManagementService} backed by Holon Datastore
 * with Virtual Thread-safe Caffeine caching.
 */
public class DefaultTenantRoleManagementService implements TenantRoleManagementService {

    private static final Logger log = LoggerFactory.getLogger(DefaultTenantRoleManagementService.class);

    private final TenantRoleManagementDatastoreHelper datastoreHelper;
    private final ViewRegistry viewRegistry;
    private final SystemDefaultPermissionRegistry defaultPermissionRegistry;
    private final TenantUserRoleResolver tenantUserRoleResolver;
    /** Null in unit tests / legacy wiring: access-change events are simply not published then. */
    private final ApplicationEventPublisher eventPublisher;
    /** Null when no cluster channel is configured: evictions stay local to this instance. */
    private final CacheInvalidationBroadcaster invalidationBroadcaster;

    /** Name of {@link #permissionEvaluationCache}, for logging/metrics correlation. */
    public static final String CACHE_NAME = "tenantPermissionEvaluation";

    /**
     * Cache for resolved permissions to optimize Virtual Thread execution, exposed through
     * Spring's {@link Cache} abstraction instead of a raw Caffeine-typed field.
     * Key: "{tenantId}:{roleName}:{viewId}:{action}" -> Boolean
     */
    private final Cache permissionEvaluationCache;

    public DefaultTenantRoleManagementService(
            TenantRoleManagementDatastoreHelper datastoreHelper,
            ViewRegistry viewRegistry,
            SystemDefaultPermissionRegistry defaultPermissionRegistry,
            TenantUserRoleResolver tenantUserRoleResolver) {
        this(datastoreHelper, viewRegistry, defaultPermissionRegistry, tenantUserRoleResolver,
                defaultPermissionEvaluationCache(), null);
    }

    /**
     * Creates a new service backed by the given {@link Cache} instead of the default per-JVM
     * Caffeine cache — e.g. to share permission evaluations across instances, or to tune
     * capacity/TTL differently from the 5-minute/50,000-entry default.
     */
    public DefaultTenantRoleManagementService(
            TenantRoleManagementDatastoreHelper datastoreHelper,
            ViewRegistry viewRegistry,
            SystemDefaultPermissionRegistry defaultPermissionRegistry,
            TenantUserRoleResolver tenantUserRoleResolver,
            Cache permissionEvaluationCache) {
        this(datastoreHelper, viewRegistry, defaultPermissionRegistry, tenantUserRoleResolver,
                permissionEvaluationCache, null);
    }

    /**
     * Creates a new service that publishes access-change events through the supplied
     * {@link ApplicationEventPublisher} (used by auto-configuration so role/permission changes can
     * be audited).
     */
    public DefaultTenantRoleManagementService(
            TenantRoleManagementDatastoreHelper datastoreHelper,
            ViewRegistry viewRegistry,
            SystemDefaultPermissionRegistry defaultPermissionRegistry,
            TenantUserRoleResolver tenantUserRoleResolver,
            ApplicationEventPublisher eventPublisher) {
        this(datastoreHelper, viewRegistry, defaultPermissionRegistry, tenantUserRoleResolver,
                defaultPermissionEvaluationCache(), eventPublisher);
    }

    /**
     * Creates a new service with the default cache that also publishes cache invalidations
     * through the supplied {@link CacheInvalidationBroadcaster} so sibling instances evict the
     * same entries.
     *
     * @param invalidationBroadcaster the cluster invalidation channel, or {@code null} to keep
     *                                evictions local to this instance
     */
    public DefaultTenantRoleManagementService(
            TenantRoleManagementDatastoreHelper datastoreHelper,
            ViewRegistry viewRegistry,
            SystemDefaultPermissionRegistry defaultPermissionRegistry,
            TenantUserRoleResolver tenantUserRoleResolver,
            ApplicationEventPublisher eventPublisher,
            CacheInvalidationBroadcaster invalidationBroadcaster) {
        this(datastoreHelper, viewRegistry, defaultPermissionRegistry, tenantUserRoleResolver,
                defaultPermissionEvaluationCache(), eventPublisher, invalidationBroadcaster);
    }

    /**
     * Creates a new service with an explicit cache and event publisher.
     */
    public DefaultTenantRoleManagementService(
            TenantRoleManagementDatastoreHelper datastoreHelper,
            ViewRegistry viewRegistry,
            SystemDefaultPermissionRegistry defaultPermissionRegistry,
            TenantUserRoleResolver tenantUserRoleResolver,
            Cache permissionEvaluationCache,
            ApplicationEventPublisher eventPublisher) {
        this(datastoreHelper, viewRegistry, defaultPermissionRegistry, tenantUserRoleResolver,
                permissionEvaluationCache, eventPublisher, null);
    }

    /**
     * Creates a new service with an explicit cache, event publisher and optional cluster
     * cache-invalidation broadcaster.
     *
     * <p>When a broadcaster is supplied, every local eviction is published as a
     * {@link CacheInvalidationEvent} and a listener is registered so evictions performed by
     * sibling instances are applied to this cache too. When it is {@code null} evictions stay
     * local-only, which is the correct behaviour for unit tests and single-JVM wiring without a
     * shared channel bean.
     */
    public DefaultTenantRoleManagementService(
            TenantRoleManagementDatastoreHelper datastoreHelper,
            ViewRegistry viewRegistry,
            SystemDefaultPermissionRegistry defaultPermissionRegistry,
            TenantUserRoleResolver tenantUserRoleResolver,
            Cache permissionEvaluationCache,
            ApplicationEventPublisher eventPublisher,
            CacheInvalidationBroadcaster invalidationBroadcaster) {
        this.datastoreHelper = Objects.requireNonNull(datastoreHelper, "datastoreHelper must not be null");
        this.viewRegistry = Objects.requireNonNull(viewRegistry, "viewRegistry must not be null");
        this.defaultPermissionRegistry = Objects.requireNonNull(defaultPermissionRegistry, "defaultPermissionRegistry must not be null");
        this.tenantUserRoleResolver = Objects.requireNonNull(tenantUserRoleResolver, "tenantUserRoleResolver must not be null");
        this.permissionEvaluationCache = Objects.requireNonNull(permissionEvaluationCache, "permissionEvaluationCache must not be null");
        this.eventPublisher = eventPublisher;
        this.invalidationBroadcaster = invalidationBroadcaster;
        if (invalidationBroadcaster != null) {
            try {
                invalidationBroadcaster.addListener(this::onRemoteInvalidation);
            } catch (RuntimeException e) {
                // Best-effort: a cache-coherence failure must not prevent the service from
                // starting; the cache TTL remains the bound on sibling staleness.
                log.warn("Could not register cache-invalidation listener for '{}': {}",
                        permissionEvaluationCache.getName(), e.getMessage());
            }
        }
    }

    private static Cache defaultPermissionEvaluationCache() {
        return new CaffeineCache(CACHE_NAME, Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofMinutes(5))
                .maximumSize(50_000)
                .build());
    }

    @Override
    @Transactional(readOnly = true)
    public List<RoleDefinition> getRoles(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        List<RoleDefinition> result = new ArrayList<>();

        // 1. Add known system roles
        for (String sysRole : defaultPermissionRegistry.getKnownSystemRoles()) {
            String displayName = formatRoleDisplayName(sysRole);
            result.add(new RoleDefinition(sysRole, displayName, "Platform baseline role", true, null));
        }

        // 2. Add tenant custom roles
        List<TenantCustomRoleEntity> customRoles = datastoreHelper.findCustomRolesByTenant(tenantId);
        for (TenantCustomRoleEntity custom : customRoles) {
            result.add(new RoleDefinition(
                    custom.getRoleName(),
                    custom.getDisplayName(),
                    custom.getDescription(),
                    false,
                    custom.getBaseRole()
            ));
        }

        return result;
    }

    @Override
    @Transactional
    @RequiresPermission("ROLE_MANAGE")
    public RoleDefinition createCustomRole(String tenantId, String roleName, String displayName, String description, String baseRole) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(roleName, "roleName must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        String normalizedRole = roleName.toUpperCase(Locale.ROOT).trim();
        if (defaultPermissionRegistry.isSystemRole(normalizedRole)) {
            throw new IllegalArgumentException("Cannot create custom role with reserved system role name: " + roleName);
        }

        TenantCustomRoleEntity entity = new TenantCustomRoleEntity(
                tenantId, normalizedRole, displayName, description, baseRole != null ? baseRole.toUpperCase(Locale.ROOT).trim() : null);
        datastoreHelper.saveCustomRole(entity);

        // If base role is specified, copy any active overrides or inherit from base
        invalidateCache(tenantId, normalizedRole);
        publishAccessChange(tenantId, TenantAccessChangeType.ROLE_CREATED, normalizedRole,
                "Created custom role '" + normalizedRole + "'"
                        + (entity.getBaseRole() != null ? " based on '" + entity.getBaseRole() + "'" : ""));

        return new RoleDefinition(entity.getRoleName(), entity.getDisplayName(), entity.getDescription(), false, entity.getBaseRole());
    }

    @Override
    @Transactional
    @RequiresPermission("ROLE_MANAGE")
    public void deleteCustomRole(String tenantId, String roleName) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(roleName, "roleName must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        String normalizedRole = roleName.toUpperCase(Locale.ROOT).trim();
        datastoreHelper.deleteCustomRole(tenantId, normalizedRole);
        invalidateCache(tenantId, normalizedRole);
        publishAccessChange(tenantId, TenantAccessChangeType.ROLE_DELETED, normalizedRole,
                "Deleted custom role '" + normalizedRole + "'");
    }

    @Override
    @Transactional(readOnly = true)
    public List<RoleMatrixItem> getRoleMatrix(String tenantId, String roleName) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(roleName, "roleName must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        String normalizedRole = roleName.toUpperCase(Locale.ROOT).trim();

        // Load all active overrides for this tenant and role
        List<TenantPermissionOverrideEntity> overrides = datastoreHelper.findOverridesByTenantAndRole(tenantId, normalizedRole);
        Map<String, Boolean> overrideMap = new HashMap<>();
        for (TenantPermissionOverrideEntity override : overrides) {
            overrideMap.put(override.getViewId() + ":" + override.getAction().toUpperCase(Locale.ROOT), override.isAllowed());
        }

        // Check if custom role has a base role
        Optional<TenantCustomRoleEntity> customRoleOpt = datastoreHelper.findCustomRole(tenantId, normalizedRole);
        String baseRole = customRoleOpt.map(TenantCustomRoleEntity::getBaseRole).orElse(null);

        List<ViewResource> allViews = viewRegistry.getAllViews();
        List<RoleMatrixItem> matrix = new ArrayList<>();

        for (ViewResource view : allViews) {
            for (String action : view.supportedActions()) {
                String normalizedAction = action.toUpperCase(Locale.ROOT);
                String key = view.viewId() + ":" + normalizedAction;

                boolean inheritedDefault;
                if (baseRole != null) {
                    inheritedDefault = defaultPermissionRegistry.isDefaultAllowed(baseRole, view.viewId(), normalizedAction);
                } else {
                    inheritedDefault = defaultPermissionRegistry.isDefaultAllowed(normalizedRole, view.viewId(), normalizedAction);
                }

                boolean allowed;
                boolean customized = false;

                if (overrideMap.containsKey(key)) {
                    allowed = overrideMap.get(key);
                    customized = true;
                } else {
                    allowed = inheritedDefault;
                }

                matrix.add(new RoleMatrixItem(
                        view.viewId(),
                        view.displayName(),
                        view.category(),
                        normalizedAction,
                        allowed,
                        customized,
                        inheritedDefault
                ));
            }
        }

        return matrix;
    }

    @Override
    @Transactional
    @RequiresPermission("ROLE_MANAGE")
    public void setActionOverride(String tenantId, String roleName, String viewId, String action, boolean allowed) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(roleName, "roleName must not be null");
        Objects.requireNonNull(viewId, "viewId must not be null");
        Objects.requireNonNull(action, "action must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        String normalizedRole = roleName.toUpperCase(Locale.ROOT).trim();
        String normalizedAction = action.toUpperCase(Locale.ROOT).trim();

        TenantPermissionOverrideEntity entity = new TenantPermissionOverrideEntity(
                tenantId, normalizedRole, viewId, normalizedAction, allowed);
        datastoreHelper.saveOverride(entity);

        invalidateCache(tenantId, normalizedRole);
        log.info("Set permission override for tenant='{}', role='{}', view='{}', action='{}' to {}",
                tenantId, normalizedRole, viewId, normalizedAction, allowed);
        publishAccessChange(tenantId, TenantAccessChangeType.ROLE_OVERRIDE_CHANGED, normalizedRole,
                "Set permission override " + viewId + ":" + normalizedAction + " to " + allowed);
    }

    @Override
    @Transactional
    @RequiresPermission("ROLE_MANAGE")
    public void resetViewToDefault(String tenantId, String roleName, String viewId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(roleName, "roleName must not be null");
        Objects.requireNonNull(viewId, "viewId must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        String normalizedRole = roleName.toUpperCase(Locale.ROOT).trim();
        datastoreHelper.deleteOverridesByView(tenantId, normalizedRole, viewId);
        invalidateCache(tenantId, normalizedRole);
        log.info("Reset view '{}' permissions to default for tenant='{}', role='{}'", viewId, tenantId, normalizedRole);
        publishAccessChange(tenantId, TenantAccessChangeType.ROLE_VIEW_RESET, normalizedRole,
                "Reset view '" + viewId + "' permissions to default");
    }

    @Override
    @Transactional
    @RequiresPermission("ROLE_MANAGE")
    public void resetRoleToDefault(String tenantId, String roleName) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(roleName, "roleName must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        String normalizedRole = roleName.toUpperCase(Locale.ROOT).trim();
        datastoreHelper.deleteOverridesByRole(tenantId, normalizedRole);
        invalidateCache(tenantId, normalizedRole);
        log.info("Reset entire role '{}' to system default for tenant='{}'", normalizedRole, tenantId);
        publishAccessChange(tenantId, TenantAccessChangeType.ROLE_RESET, normalizedRole,
                "Reset entire role '" + normalizedRole + "' to system default");
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isActionPermitted(String tenantId, String roleName, String viewId, String action) {
        if (tenantId == null || roleName == null || viewId == null || action == null) {
            return false;
        }
        TenantContext.requireMatchingTenant(tenantId);

        String normalizedRole = roleName.toUpperCase(Locale.ROOT).trim();
        String normalizedAction = action.toUpperCase(Locale.ROOT).trim();
        String cacheKey = tenantId + ":" + normalizedRole + ":" + viewId + ":" + normalizedAction;

        Boolean allowed = permissionEvaluationCache.get(cacheKey,
                () -> evaluatePermission(tenantId, normalizedRole, viewId, normalizedAction));
        return Boolean.TRUE.equals(allowed);
    }

    private boolean evaluatePermission(String tenantId, String roleName, String viewId, String action) {
        // 1. Check explicit override first — including for ADMIN/OWNER, so a tenant can
        //    explicitly deny a specific action even to a role that defaults to full access.
        Optional<TenantPermissionOverrideEntity> override = datastoreHelper.findOverride(tenantId, roleName, viewId, action);
        if (override.isPresent()) {
            return override.get().isAllowed();
        }

        // 2. ADMIN/OWNER default to full access (registry baseline restates this as *:*).
        if (SystemRole.ADMIN.equals(roleName) || SystemRole.OWNER.equals(roleName)) {
            return true;
        }

        // 3. Check if custom role has a base role
        Optional<TenantCustomRoleEntity> customRole = datastoreHelper.findCustomRole(tenantId, roleName);
        if (customRole.isPresent() && customRole.get().getBaseRole() != null) {
            String baseRole = customRole.get().getBaseRole().toUpperCase(Locale.ROOT);
            Optional<TenantPermissionOverrideEntity> baseOverride = datastoreHelper.findOverride(tenantId, baseRole, viewId, action);
            if (baseOverride.isPresent()) {
                return baseOverride.get().isAllowed();
            }
            return defaultPermissionRegistry.isDefaultAllowed(baseRole, viewId, action);
        }

        // 4. Fallback to platform system baseline default
        return defaultPermissionRegistry.isDefaultAllowed(roleName, viewId, action);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isViewPermitted(String tenantId, String roleName, String viewId) {
        return isActionPermitted(tenantId, roleName, viewId, ViewAction.READ);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean currentUserCanAccessView(String viewId) {
        return currentUserCanPerformAction(viewId, ViewAction.READ);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean currentUserCanPerformAction(String viewId, String action) {
        return TenantContext.get()
                .flatMap(tenant -> resolveCurrentUserRole(tenant.tenantId())
                        .map(role -> isActionPermitted(tenant.tenantId(), role, viewId, action)))
                .orElse(false);
    }

    @Override
    @Transactional(readOnly = true)
    public Set<String> getCurrentUserPermittedActions(String viewId) {
        Optional<String> tenantIdOpt = TenantContext.get().map(t -> t.tenantId());
        if (tenantIdOpt.isEmpty()) {
            return Set.of();
        }

        String tenantId = tenantIdOpt.get();
        Optional<String> roleOpt = resolveCurrentUserRole(tenantId);
        if (roleOpt.isEmpty()) {
            return Set.of();
        }

        String role = roleOpt.get();
        Optional<ViewResource> viewResource = viewRegistry.getView(viewId);
        if (viewResource.isEmpty()) {
            return Set.of();
        }

        return viewResource.get().supportedActions().stream()
                .filter(action -> isActionPermitted(tenantId, role, viewId, action))
                .collect(Collectors.toUnmodifiableSet());
    }

    private Optional<String> resolveCurrentUserRole(String tenantId) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth.getName() == null) {
            return Optional.empty();
        }

        return tenantUserRoleResolver.resolve(tenantId, auth.getName())
                .map(TenantUserRoleResolver.ResolvedTenantUserRole::effectiveRole);
    }

    private void invalidateCache(String tenantId, String roleName) {
        // Spring's Cache abstraction exposes no key-enumeration API, so this only precisely
        // evicts matching entries when the cache is Caffeine-backed (the default); for any
        // other Cache implementation, fall back to a full clear — a safe superset (a spurious
        // re-evaluation for another tenant/role, never a stale permission decision).
        String prefix = tenantId + ":" + roleName + ":";
        if (permissionEvaluationCache instanceof CaffeineCache caffeineCache) {
            com.github.benmanes.caffeine.cache.Cache<Object, Object> nativeCache = caffeineCache.getNativeCache();
            nativeCache.asMap().keySet().removeIf(key -> key instanceof String s && s.startsWith(prefix));
        } else {
            permissionEvaluationCache.clear();
        }
        // A role-wide eviction removes every cached evaluation of that role across views and
        // actions — an unknown set on sibling instances — while CacheInvalidationEvent carries
        // one key or a whole-cache clear. Clear the cache remotely so no stale decision survives.
        publishInvalidation(CacheInvalidationEvent.clear(permissionEvaluationCache.getName()));
    }

    private void publishInvalidation(CacheInvalidationEvent event) {
        if (invalidationBroadcaster == null) {
            return;
        }
        try {
            invalidationBroadcaster.publish(event);
        } catch (RuntimeException e) {
            // Best-effort by contract: the local entry is already evicted and a broken transport
            // must never fail the role/permission write that triggered the eviction.
            log.warn("Failed to publish cache invalidation for '{}' key '{}': {}",
                    event.cacheName(), event.key(), e.getMessage(), e);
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
        if (!permissionEvaluationCache.getName().equals(event.cacheName())) {
            return;
        }
        try {
            if (event.isClearAll()) {
                permissionEvaluationCache.clear();
            } else {
                // Cache keys are "tenantId:ROLE:viewId:ACTION"; a remote entry event carries the
                // same format, so an exact evict is precise for any Cache implementation.
                permissionEvaluationCache.evict(event.key());
            }
        } catch (RuntimeException e) {
            log.warn("Failed to apply remote cache invalidation for '{}' key '{}': {}",
                    event.cacheName(), event.key(), e.getMessage(), e);
        }
    }

    /**
     * Publishes a {@link TenantAccessChangeEvent} for audit listeners. Best-effort: a listener
     * failure must not roll back a role/permission change that already succeeded.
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

    private String formatRoleDisplayName(String roleName) {
        String lower = roleName.toLowerCase(Locale.ROOT).replace('_', ' ');
        return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
    }
}

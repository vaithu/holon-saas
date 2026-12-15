package com.holonplatform.multitenancy.starter;

import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.onboarding.event.TenantOnboardingCompletedEvent;
import com.holonplatform.multitenant.permissions.SystemPermissionContext;
import com.holonplatform.multitenant.permissions.TenantPermissionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;

import java.util.Objects;

/**
 * Seeds a newly provisioned workspace with its default role-to-permission grants.
 *
 * <h2>Why this lives in the starter</h2>
 * <p>Without seeding, a brand-new workspace has <em>no</em> permission grants at all — not even
 * {@code ADMIN} — so every {@code @RequiresPermission} check denies until an operator inserts
 * rows by hand. Seeding needs both {@code tenant-onboarding} (for the event) and
 * {@code tenant-permissions} (for the grants), and neither module depends on the other. The
 * starter depends on both, so it owns the wiring; applications that cherry-pick modules instead
 * of using the starter must call
 * {@link TenantPermissionService#seedDefaultPermissions(String)} themselves.</p>
 *
 * <h2>Why it runs in an explicit system scope</h2>
 * <p>Permission writes are guarded by {@code @RequiresPermission}, and onboarding happens before
 * any user exists. The call therefore runs inside {@link SystemPermissionContext#runAsSystem}
 * — an explicit marker that only framework bootstrap code can set — rather than relying on
 * "no authentication present", which would also let an unauthenticated request through.</p>
 *
 * <h2>Failure handling</h2>
 * <p>The workspace is already provisioned and ACTIVE by the time this listener runs. A seeding
 * failure is logged at ERROR and not rethrown, so it cannot roll back or strand a successfully
 * provisioned tenant; seeding is idempotent, so it can be retried.</p>
 */
public class TenantPermissionSeedingListener {

    private static final Logger log = LoggerFactory.getLogger(TenantPermissionSeedingListener.class);

    private final TenantPermissionService permissionService;

    public TenantPermissionSeedingListener(TenantPermissionService permissionService) {
        this.permissionService = Objects.requireNonNull(permissionService, "permissionService must not be null");
    }

    @EventListener
    public void onOnboardingCompleted(TenantOnboardingCompletedEvent event) {
        String tenantId = event.getTenantId();
        try {
            // The tenant's own schema is where the grants live, so the context must be bound —
            // and this listener runs during onboarding, before any request-scoped binding exists.
            TenantContextTemplate.run(event.getTenant(), () ->
                    SystemPermissionContext.runAsSystem(() ->
                            permissionService.seedDefaultPermissions(tenantId)));
            log.debug("Default permissions seeded for workspace '{}'", tenantId);
        } catch (RuntimeException e) {
            log.error("Failed to seed default permissions for workspace '{}'. The workspace is "
                    + "provisioned but its members may have no permissions until seeding is retried.",
                    tenantId, e);
        }
    }
}

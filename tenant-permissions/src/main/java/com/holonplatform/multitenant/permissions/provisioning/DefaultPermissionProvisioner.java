package com.holonplatform.multitenant.permissions.provisioning;

import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.onboarding.event.TenantOnboardingCompletedEvent;
import com.holonplatform.multitenant.permissions.SystemPermissionContext;
import com.holonplatform.multitenant.permissions.TenantPermissionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Provisions default role→permission grants when a tenant is activated (onboarding completed),
 * including per-plan defaults when a {@link PlanPermissionDefaultsProvider} bean is available.
 *
 * <h2>Why this lives in tenant-permissions</h2>
 * <p>Permission writes live in this module's schema and are guarded by
 * {@code @RequiresPermission("PERMISSION_MANAGE")}. Seeding must run in an explicit
 * {@link SystemPermissionContext} with the tenant's {@link
 * com.holonplatform.multitenant.TenantContext} bound, because onboarding happens before any
 * authenticated request exists.
 *
 * <h2>Overlap with the starter listener</h2>
 * <p>The starter ships a baseline-only seeding listener. Both are idempotent, so when both are
 * present the baseline seed simply runs twice and only this provisioner adds plan-specific
 * grants. Applications can disable either with
 * {@code holon.tenant.permissions.seed-on-onboarding=false} (starter) or
 * {@code holon.tenant.permissions.plan-provisioning-enabled=false} (this bean).
 *
 * <h2>Failure handling</h2>
 * <p>The tenant is already provisioned and ACTIVE when onboarding completes; a provisioning
 * failure is logged at ERROR and not rethrown so it cannot strand a working tenant. Seeding is
 * idempotent and can be retried.
 */
public class DefaultPermissionProvisioner {

    private static final Logger log = LoggerFactory.getLogger(DefaultPermissionProvisioner.class);

    private final ObjectProvider<TenantPermissionService> permissionServiceProvider;
    private final ObjectProvider<PlanPermissionDefaultsProvider> planDefaultsProvider;

    public DefaultPermissionProvisioner(ObjectProvider<TenantPermissionService> permissionServiceProvider,
                                        ObjectProvider<PlanPermissionDefaultsProvider> planDefaultsProvider) {
        this.permissionServiceProvider = Objects.requireNonNull(permissionServiceProvider,
                "permissionServiceProvider must not be null");
        this.planDefaultsProvider = planDefaultsProvider;
    }

    /**
     * Listens for tenant activation through onboarding completion.
     */
    @EventListener
    public void onTenantOnboardingCompleted(TenantOnboardingCompletedEvent event) {
        if (event != null) {
            provision(event.getTenant());
        }
    }

    /**
     * Seeds baseline permissions and then applies per-plan grants for the given tenant. Safe to
     * call repeatedly.
     */
    public void provision(TenantDetails tenant) {
        Objects.requireNonNull(tenant, "tenant must not be null");
        TenantPermissionService service = permissionServiceProvider.getIfAvailable();
        if (service == null) {
            log.warn("No TenantPermissionService bean available — cannot provision default "
                    + "permissions for tenant '{}'", tenant.tenantId());
            return;
        }
        String tenantId = tenant.tenantId();
        try {
            TenantContextTemplate.run(tenant, () -> SystemPermissionContext.runAsSystem(() -> {
                service.seedDefaultPermissions(tenantId);
                applyPlanDefaults(tenant, service);
            }));
            log.info("Provisioned default permissions for tenant '{}' (plan {})",
                    tenantId, tenant.plan());
        } catch (RuntimeException e) {
            log.error("Failed to provision default permissions for tenant '{}' (plan {}). The tenant "
                    + "is provisioned but its members may have no permissions until seeding is retried.",
                    tenantId, tenant.plan(), e);
        }
    }

    private void applyPlanDefaults(TenantDetails tenant, TenantPermissionService service) {
        PlanPermissionDefaultsProvider provider = planDefaultsProvider != null
                ? planDefaultsProvider.getIfAvailable() : null;
        if (provider == null) {
            return;
        }
        Map<String, Set<String>> planDefaults =
                provider.defaultsForTenant(tenant.tenantId(), tenant.plan());
        if (planDefaults == null || planDefaults.isEmpty()) {
            return;
        }
        for (Map.Entry<String, Set<String>> entry : planDefaults.entrySet()) {
            String role = entry.getKey();
            Set<String> rawPermissions = entry.getValue();
            if (role == null || role.isBlank() || rawPermissions == null || rawPermissions.isEmpty()) {
                continue;
            }
            Set<String> permissions = new LinkedHashSet<>();
            for (String permission : rawPermissions) {
                if (permission != null && !permission.isBlank()) {
                    permissions.add(permission.trim());
                }
            }
            if (!permissions.isEmpty()) {
                service.grantPermissions(tenant.tenantId(), role.trim(), permissions);
            }
        }
    }
}

package com.holonplatform.multitenant.demo.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.audit.AuditAction;
import com.holonplatform.multitenant.audit.AuditSeverity;
import com.holonplatform.multitenant.audit.annotation.Audited;
import com.holonplatform.multitenant.billing.Subscription;
import com.holonplatform.multitenant.billing.SubscriptionStatus;
import com.holonplatform.multitenant.billing.TenantBillingService;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;

/**
 * Changes a workspace's plan, which is what makes the plan and feature gates in
 * {@link ReportService} flip from refusing to allowing (F12).
 *
 * <h2>Why this goes through billing, not the platform admin service</h2>
 * <p>A plan change is a <em>subscription</em> operation: it belongs to the tenant's own billing
 * record, in the tenant's own schema, and it is what a workspace owner is allowed to do.
 * {@code TenantAdminService} is the platform operator's control-plane API and requires the
 * platform-admin authority — a workspace owner must not be able to reach it.</p>
 *
 * <p>The tenant record still has to follow, because plan and feature checks read
 * {@link TenantDetails#plan()}. Billing publishes {@code TenantPlanChangedEvent} after commit and
 * {@code tenant-onboarding} copies the new plan onto the tenant record and evicts the cached
 * details, so the next request already sees the new plan. This service therefore does not touch
 * the control plane or the cache itself.</p>
 */
@Service
public class DemoPlanService {

    private static final Logger log = LoggerFactory.getLogger(DemoPlanService.class);

    private final TenantBillingService billingService;
    private final TenantDetailsLoader tenantDetailsLoader;

    public DemoPlanService(TenantBillingService billingService, TenantDetailsLoader tenantDetailsLoader) {
        this.billingService      = Objects.requireNonNull(billingService, "billingService must not be null");
        this.tenantDetailsLoader = Objects.requireNonNull(tenantDetailsLoader,
                "tenantDetailsLoader must not be null");
    }

    /**
     * Moves the given workspace onto a different plan.
     *
     * @return the tenant as it now stands, reloaded after the plan change has been applied
     */
    @RequiresPermission(value = DemoRoles.PLAN_MANAGE,
            message = "Only the workspace owner may change the plan.")
    @Audited(action = AuditAction.PLAN_CHANGED,
            resourceType = "Tenant",
            resourceIdExpression = "#tenantId",
            severity = AuditSeverity.WARNING,
            description = "Workspace plan changed")
    public TenantDetails changePlan(String tenantId, TenantPlan newPlan) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(newPlan, "newPlan must not be null");

        TenantDetails before = tenantDetailsLoader.load(tenantId);

        // A workspace that has never subscribed starts on the plan it already has, so that the
        // subsequent changePlan is a real transition and publishes the plan-changed event.
        if (billingService.findByTenant(tenantId).isEmpty()) {
            Instant now = Instant.now();
            billingService.save(new Subscription(tenantId, before.plan(), SubscriptionStatus.ACTIVE,
                    now, now.plus(30, ChronoUnit.DAYS), null, null, null));
        }

        billingService.changePlan(tenantId, newPlan);

        log.info("Workspace '{}' moved to plan {}", tenantId, newPlan);
        return tenantDetailsLoader.load(tenantId);
    }
}

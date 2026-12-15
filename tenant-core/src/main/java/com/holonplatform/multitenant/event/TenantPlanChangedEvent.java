package com.holonplatform.multitenant.event;

import com.holonplatform.multitenant.TenantPlan;
import org.springframework.context.ApplicationEvent;

import java.util.Objects;

/**
 * Published when a tenant's {@link TenantPlan} changes, for example after a subscription plan
 * change in the billing module.
 *
 * <p>The plan stored on {@link com.holonplatform.multitenant.TenantDetails} is what plan and
 * feature checks actually read, so a billing-side plan change must be reflected there. Modules
 * that own the tenant record listen for this event and update it, then evict any cached tenant
 * details.</p>
 *
 * <p>Like {@link TenantStatusChangedEvent}, this is a platform-level event and is not a
 * {@link TenantScopedEvent}.</p>
 */
public class TenantPlanChangedEvent extends ApplicationEvent {

	private static final long serialVersionUID = 1L;

	private final String tenantId;
	private final TenantPlan previousPlan;
	private final TenantPlan newPlan;

	public TenantPlanChangedEvent(Object source, String tenantId, TenantPlan previousPlan, TenantPlan newPlan) {
		super(source);
		this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
		this.previousPlan = previousPlan;
		this.newPlan = Objects.requireNonNull(newPlan, "newPlan must not be null");
	}

	public String getTenantId() {
		return tenantId;
	}

	/** The plan before the change, or {@code null} when unknown. */
	public TenantPlan getPreviousPlan() {
		return previousPlan;
	}

	public TenantPlan getNewPlan() {
		return newPlan;
	}
}

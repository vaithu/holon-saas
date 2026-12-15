package com.holonplatform.multitenant.event;

import com.holonplatform.multitenant.TenantStatus;
import org.springframework.context.ApplicationEvent;

import java.util.Objects;

/**
 * Published when a tenant's lifecycle {@link TenantStatus} changes (for example when a platform
 * administrator suspends or reactivates a tenant).
 *
 * <p>This event is deliberately <em>not</em> a {@link TenantScopedEvent}: it is a platform-level
 * notification about a tenant, and listeners typically run with no tenant bound. Listeners that
 * need to touch the tenant's own schema must bind the context explicitly with
 * {@link com.holonplatform.multitenant.TenantContextTemplate}.</p>
 *
 * <p>Publishers should emit this event <em>after</em> the status change has been committed, so
 * that listeners which evict caches or re-resolve tenants never observe uncommitted state.</p>
 */
public class TenantStatusChangedEvent extends ApplicationEvent {

	private static final long serialVersionUID = 1L;

	private final String tenantId;
	private final TenantStatus previousStatus;
	private final TenantStatus newStatus;

	public TenantStatusChangedEvent(Object source, String tenantId, TenantStatus previousStatus,
			TenantStatus newStatus) {
		super(source);
		this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
		this.previousStatus = previousStatus;
		this.newStatus = Objects.requireNonNull(newStatus, "newStatus must not be null");
	}

	public String getTenantId() {
		return tenantId;
	}

	/** The status before the change, or {@code null} when unknown. */
	public TenantStatus getPreviousStatus() {
		return previousStatus;
	}

	public TenantStatus getNewStatus() {
		return newStatus;
	}
}

package com.holonplatform.multitenant.lifecycle;

import org.springframework.context.ApplicationEvent;

import java.util.Objects;

/**
 * Local Spring event announcing that cached tenant details for {@code tenantId} are stale and
 * must be evicted.
 *
 * <p>Published by {@link ApplicationEventTenantCacheInvalidationPublisher} and consumed by the
 * local cache-invalidation listener. A distributed {@link TenantCacheInvalidationPublisher}
 * implementation (e.g. Redis pub/sub) is expected to deliver an equivalent notification to the
 * other instances, which then publish this event locally.
 */
public class TenantCacheInvalidationEvent extends ApplicationEvent {

	private static final long serialVersionUID = 1L;

	private final String tenantId;
	private final String reason;

	public TenantCacheInvalidationEvent(Object source, String tenantId, String reason) {
		super(source);
		this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
		this.reason = reason;
	}

	public String getTenantId() {
		return tenantId;
	}

	public String getReason() {
		return reason;
	}
}

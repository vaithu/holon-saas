package com.holonplatform.multitenant.lifecycle;

import org.springframework.context.ApplicationEventPublisher;

import java.util.Objects;

/**
 * Default {@link TenantCacheInvalidationPublisher}: publishes a local
 * {@link TenantCacheInvalidationEvent}. It does <strong>not</strong> coordinate across JVMs;
 * see {@link TenantCacheInvalidationPublisher} for the multi-instance contract.
 */
public class ApplicationEventTenantCacheInvalidationPublisher implements TenantCacheInvalidationPublisher {

	private final ApplicationEventPublisher eventPublisher;

	public ApplicationEventTenantCacheInvalidationPublisher(ApplicationEventPublisher eventPublisher) {
		this.eventPublisher = Objects.requireNonNull(eventPublisher, "eventPublisher must not be null");
	}

	@Override
	public void publishInvalidation(String tenantId, String reason) {
		Objects.requireNonNull(tenantId, "tenantId must not be null");
		eventPublisher.publishEvent(new TenantCacheInvalidationEvent(this, tenantId, reason));
	}
}

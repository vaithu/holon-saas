package com.holonplatform.multitenant.admin.internal;

import com.holonplatform.multitenant.CachingTenantDetailsLoader;
import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.event.TenantStatusChangedEvent;
import com.holonplatform.multitenant.lifecycle.TenantCacheInvalidationEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;

import java.util.Objects;

/**
 * Evicts locally cached tenant details when this instance learns that a tenant changed.
 *
 * <p>Listens both to {@link TenantCacheInvalidationEvent} (the local delivery path of a
 * {@link com.holonplatform.multitenant.lifecycle.TenantCacheInvalidationPublisher}, including a
 * distributed implementation's delivery on other instances) and to
 * {@link TenantStatusChangedEvent} (belt and braces for publishers that only emit the status
 * event).
 */
public class TenantCacheInvalidationListener {

	private static final Logger log = LoggerFactory.getLogger(TenantCacheInvalidationListener.class);

	private final ObjectProvider<TenantDetailsLoader> loaderProvider;

	public TenantCacheInvalidationListener(ObjectProvider<TenantDetailsLoader> loaderProvider) {
		this.loaderProvider = Objects.requireNonNull(loaderProvider, "loaderProvider must not be null");
	}

	@EventListener
	public void onCacheInvalidated(TenantCacheInvalidationEvent event) {
		evict(event.getTenantId(), event.getReason());
	}

	@EventListener
	public void onStatusChanged(TenantStatusChangedEvent event) {
		evict(event.getTenantId(), "status-changed");
	}

	private void evict(String tenantId, String reason) {
		try {
			TenantDetailsLoader loader = loaderProvider.getIfAvailable();
			if (loader instanceof CachingTenantDetailsLoader caching) {
				caching.invalidate(tenantId);
				log.debug("Evicted cached tenant details for '{}' ({})", tenantId, reason);
			}
		} catch (RuntimeException e) {
			log.error("Failed to evict cached tenant details for '{}' ({})", tenantId, reason, e);
		}
	}
}

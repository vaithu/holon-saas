package com.holonplatform.multitenant.admin;

import com.holonplatform.multitenant.CachingTenantDetailsLoader;
import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.admin.internal.TenantCacheInvalidationListener;
import com.holonplatform.multitenant.event.TenantStatusChangedEvent;
import com.holonplatform.multitenant.lifecycle.TenantCacheInvalidationEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import static org.mockito.Mockito.*;

class TenantCacheInvalidationListenerTest {

	@Test
	@DisplayName("evicts the cached loader on invalidation and status-change events")
	@SuppressWarnings("unchecked")
	void evictsOnBothEvents() {
		CachingTenantDetailsLoader cache = mock(CachingTenantDetailsLoader.class);
		ObjectProvider<TenantDetailsLoader> provider = mock(ObjectProvider.class);
		when(provider.getIfAvailable()).thenReturn(cache);
		TenantCacheInvalidationListener listener = new TenantCacheInvalidationListener(provider);

		listener.onCacheInvalidated(new TenantCacheInvalidationEvent(this, "acme", "suspended"));
		listener.onStatusChanged(new TenantStatusChangedEvent(this, "acme",
				TenantStatus.ACTIVE, TenantStatus.SUSPENDED));

		verify(cache, times(2)).invalidate("acme");
	}

	@Test
	@DisplayName("does nothing when the configured loader is not caching")
	@SuppressWarnings("unchecked")
	void nonCachingLoaderIsIgnored() {
		TenantDetailsLoader loader = tenantId -> null;
		ObjectProvider<TenantDetailsLoader> provider = mock(ObjectProvider.class);
		when(provider.getIfAvailable()).thenReturn(loader);
		TenantCacheInvalidationListener listener = new TenantCacheInvalidationListener(provider);

		listener.onCacheInvalidated(new TenantCacheInvalidationEvent(this, "acme", "suspended"));

		verify(provider).getIfAvailable();
	}
}

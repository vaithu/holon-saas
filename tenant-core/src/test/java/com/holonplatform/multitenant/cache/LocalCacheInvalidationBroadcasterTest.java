package com.holonplatform.multitenant.cache;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for {@link LocalCacheInvalidationBroadcaster}'s prefix-scoped delivery and the safe
 * fallback for listeners that only handle whole-cache or single-key events.
 */
class LocalCacheInvalidationBroadcasterTest {

	@Test
	@DisplayName("publishPrefix delivers a prefix event to prefix-aware listeners")
	void publishPrefix_deliversPrefixEvent() {
		LocalCacheInvalidationBroadcaster broadcaster = new LocalCacheInvalidationBroadcaster();
		List<CacheInvalidationPrefixEvent> events = new ArrayList<>();
		broadcaster.addListener(new CacheInvalidationListener() {
			@Override
			public void onInvalidation(CacheInvalidationEvent event) {
				// entry events are not under test here
			}

			@Override
			public void onPrefixInvalidation(CacheInvalidationPrefixEvent event) {
				events.add(event);
			}
		});

		broadcaster.publishPrefix("tenantUserResolution", "acme|");

		assertThat(events).hasSize(1);
		assertThat(events.get(0).cacheName()).isEqualTo("tenantUserResolution");
		assertThat(events.get(0).keyPrefix()).isEqualTo("acme|");
	}

	@Test
	@DisplayName("a legacy listener receives a clear fallback for a prefix event")
	void publishPrefix_legacyListenerGetsClear() {
		LocalCacheInvalidationBroadcaster broadcaster = new LocalCacheInvalidationBroadcaster();
		List<CacheInvalidationEvent> legacyEvents = new ArrayList<>();
		broadcaster.addListener(legacyEvents::add);

		broadcaster.publishPrefix("tenantUserResolution", "acme|");

		assertThat(legacyEvents).hasSize(1);
		assertThat(legacyEvents.get(0).cacheName()).isEqualTo("tenantUserResolution");
		assertThat(legacyEvents.get(0).isClearAll()).isTrue();
		assertThat(legacyEvents.get(0).key()).isNull();
	}

	@Test
	@DisplayName("the default broadcaster fallback publishes a full clear for publishPrefix")
	void defaultPublishPrefix_fallsBackToClear() {
		List<CacheInvalidationEvent> published = new ArrayList<>();
		CacheInvalidationBroadcaster custom = new CacheInvalidationBroadcaster() {
			@Override
			public void publish(CacheInvalidationEvent event) {
				published.add(event);
			}

			@Override
			public void addListener(CacheInvalidationListener listener) {
				// no-op
			}
		};

		custom.publishPrefix("tenantPermissionEvaluation", "acme:SALESMAN:");

		assertThat(published).hasSize(1);
		assertThat(published.get(0).isClearAll()).isTrue();
		assertThat(published.get(0).cacheName()).isEqualTo("tenantPermissionEvaluation");
	}
}

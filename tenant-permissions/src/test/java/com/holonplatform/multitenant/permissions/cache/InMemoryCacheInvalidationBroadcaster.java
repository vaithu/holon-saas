package com.holonplatform.multitenant.permissions.cache;

import com.holonplatform.multitenant.cache.CacheInvalidationBroadcaster;
import com.holonplatform.multitenant.cache.CacheInvalidationEvent;
import com.holonplatform.multitenant.cache.CacheInvalidationListener;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * In-memory {@link CacheInvalidationBroadcaster} for tests: records every published event and
 * dispatches it synchronously to all registered listeners, the way a cluster transport fans an
 * event out to every instance. No Redis required.
 */
public class InMemoryCacheInvalidationBroadcaster implements CacheInvalidationBroadcaster {

    private final List<CacheInvalidationListener> listeners = new CopyOnWriteArrayList<>();
    private final List<CacheInvalidationEvent> publishedEvents = new CopyOnWriteArrayList<>();
    private boolean publishing;

    @Override
    public void publish(CacheInvalidationEvent event) {
        if (publishing) {
            // A listener that re-publishes would echo forever in production; fail loudly in tests
            // rather than recurse until the stack overflows.
            throw new IllegalStateException(
                    "A listener re-published an invalidation while an event was being dispatched: " + event);
        }
        publishedEvents.add(event);
        publishing = true;
        try {
            for (CacheInvalidationListener listener : new ArrayList<>(listeners)) {
                listener.onInvalidation(event);
            }
        } finally {
            publishing = false;
        }
    }

    @Override
    public void addListener(CacheInvalidationListener listener) {
        listeners.add(listener);
    }

    public List<CacheInvalidationEvent> getPublishedEvents() {
        return List.copyOf(publishedEvents);
    }

    public int getListenerCount() {
        return listeners.size();
    }
}

package com.holonplatform.multitenant.lifecycle;

/**
 * Cross-instance invalidation hook for cached tenant details.
 *
 * <p>{@link com.holonplatform.multitenant.CachingTenantDetailsLoader} caches each
 * {@link com.holonplatform.multitenant.TenantDetails} in-process (or in a shared cache). Evicting
 * it on the instance that handled an administrative write prevents that instance from serving a
 * suspended tenant, but every other instance would keep its own copy until the TTL elapses —
 * i.e. keep serving a suspended tenant for up to {@code holon.tenant.details-cache-ttl-ms}.
 * This SPI is the publish side of the hook: after a committed status/lifecycle change the
 * writer publishes an invalidation that every instance consumes (a broker, Redis pub/sub, a
 * database notification, ...) and turns back into a local cache eviction.
 *
 * <p>The default implementation, {@link ApplicationEventTenantCacheInvalidationPublisher}, only
 * publishes a local Spring {@link TenantCacheInvalidationEvent} and reports
 * {@link #isDistributed()} as {@code false}. For a single instance that is all that is needed;
 * a multi-instance deployment must register a distributed implementation (or keep the cache TTL
 * very short and accept the stale window). A missing distributed implementation does not fail
 * writes — the TTL is the backstop — but it is logged as a warning at startup.
 *
 * <p>A cluster implementation should publish the invalidation through
 * {@link com.holonplatform.multitenant.cache.CacheInvalidationBroadcaster} (the framework's
 * transport-agnostic pub/sub channel, backed by Redis when {@code tenant-cache-redis} is on the
 * classpath) and republish the received event locally as a
 * {@link TenantCacheInvalidationEvent}, so {@code TenantCacheInvalidationListener} evicts the
 * cached details on every instance.
 */
@FunctionalInterface
public interface TenantCacheInvalidationPublisher {

	/**
	 * Publishes an invalidation for {@code tenantId} to every instance that serves the tenant.
	 *
	 * @param tenantId the tenant whose cached details must be evicted; must not be null
	 * @param reason   short reason code for logs/observability, e.g. {@code "suspended"}
	 */
	void publishInvalidation(String tenantId, String reason);

	/** Convenience overload using a generic reason. */
	default void publishInvalidation(String tenantId) {
		publishInvalidation(tenantId, "lifecycle");
	}

	/**
	 * Whether this implementation reaches other instances. Mirrors
	 * {@link com.holonplatform.multitenant.job.JobLock#isDistributed()} so startup diagnostics
	 * can warn about single-instance hooks.
	 */
	default boolean isDistributed() {
		return false;
	}
}

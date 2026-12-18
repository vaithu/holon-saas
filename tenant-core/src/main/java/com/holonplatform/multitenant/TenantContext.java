package com.holonplatform.multitenant;

import java.util.Optional;

/**
 * Thread-bound holder for the {@link TenantDetails} of the currently executing request.
 *
 * <h2>Virtual Thread Compatibility (Java 21+)</h2>
 * <p>This class is optimized for Virtual Threads introduced in Java 21 and stable in Java 25.
 * With Virtual Threads:</p>
 * <ul>
 *   <li><strong>Memory efficiency:</strong> Each VT gets isolated ThreadLocal slot (~8KB stack)
 *       vs platform threads (~1MB), enabling millions of concurrent requests</li>
 *   <li><strong>Performance:</strong> Context switch time reduced to sub-microsecond</li>
 *   <li><strong>Safety:</strong> No InheritableThreadLocal needed; each VT is independent</li>
 * </ul>
 *
 * <h2>Lifecycle</h2>
 * <ol>
 *   <li>The {@link com.holonplatform.multitenant.filter.TenantContextFilter}
 *       calls {@link #set(TenantDetails)} at the beginning of every HTTP request.</li>
 *   <li>Service / UI code calls {@link #get()} or {@link #require()} to read the current tenant.</li>
 *   <li>The filter calls {@link #clear()} in a {@code finally} block when the request is not
 *       async-started (an async dispatch re-binds the tenant from a request attribute).</li>
 * </ol>
 *
 * <h2>Virtual Thread Usage Pattern</h2>
 * <pre>{@code
 * try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
 *     TenantContext.set(tenant);
 *     try {
 *         // Service code here
 *     } finally {
 *         TenantContext.clear();  // Always cleared
 *     }
 * }
 * }</pre>
 *
 * <h2>Thread pools / async code</h2>
 * <p>A regular {@link ThreadLocal} is used intentionally. {@code InheritableThreadLocal}
 * is intentionally avoided because thread pool reuse causes values to bleed between
 * unrelated tasks. Use
 * {@link com.holonplatform.multitenant.async.TenantAwareTaskDecorator}
 * (or the {@link com.holonplatform.multitenant.async.TenantContextRunnable} /
 * {@link com.holonplatform.multitenant.async.TenantContextCallable} wrappers)
 * to propagate the tenant context explicitly to background threads or virtual thread scope tasks.
 *
 * <h2>Thread safety</h2>
 * <p>All methods are static and operate only on thread-local state; the class itself carries
 * no instance state and is therefore trivially thread-safe. With Virtual Threads, each VT
 * gets its own isolated ThreadLocal slot, making this pattern even more efficient than with
 * platform threads.</p>
 */
public final class TenantContext {

	private static final ThreadLocal<TenantDetails> CONTEXT = new ThreadLocal<>();

	/** Utility class — not instantiable. */
	private TenantContext() {
	}

	// -------------------------------------------------------------------------
	// Write
	// -------------------------------------------------------------------------

	/**
	 * Binds the supplied {@link TenantDetails} to the current thread.
	 *
	 * <p>Any previous value is silently replaced. Callers are responsible for
	 * calling {@link #clear()} when the context is no longer needed.
	 *
	 * @param tenant the resolved tenant — must not be null
	 * @throws NullPointerException if {@code tenant} is null
	 */
	public static void set(TenantDetails tenant) {
		if (tenant == null) {
			throw new NullPointerException("TenantDetails must not be null — use clear() to remove the tenant");
		}
		CONTEXT.set(tenant);
	}

	/**
	 * Removes the {@link TenantDetails} bound to the current thread.
	 * Safe to call even when no context is set.
	 */
	public static void clear() {
		CONTEXT.remove();
	}

	// -------------------------------------------------------------------------
	// Read
	// -------------------------------------------------------------------------

	/**
	 * Returns the {@link TenantDetails} currently bound to this thread, or
	 * {@link Optional#empty()} if none has been set.
	 */
	public static Optional<TenantDetails> get() {
		return Optional.ofNullable(CONTEXT.get());
	}

	/**
	 * Returns the {@link TenantDetails} currently bound to this thread.
	 *
	 * @throws com.holonplatform.multitenant.exception.TenantContextException
	 *         if no tenant is bound to the current thread
	 */
	public static TenantDetails require() {
		TenantDetails tenant = CONTEXT.get();
		if (tenant == null) {
			throw new com.holonplatform.multitenant.exception.TenantContextException(
					"No TenantDetails bound to the current thread. "
					+ "Ensure TenantContextFilter is registered and has executed before this call.");
		}
		return tenant;
	}

	/**
	 * Returns {@code true} if a {@link TenantDetails} is bound to the current thread.
	 */
	public static boolean isSet() {
		return CONTEXT.get() != null;
	}

	/**
	 * Returns the tenant ID for the current thread, or {@link Optional#empty()} if none.
	 *
	 * <p>Equivalent to {@code TenantContext.get().map(TenantDetails::tenantId)}.
	 */
	public static Optional<String> currentTenantId() {
		return get().map(TenantDetails::tenantId);
	}

	/**
	 * Returns the tenant ID for the current thread, or {@code null} if no tenant is set.
	 *
	 * <p>This is the <strong>high-throughput</strong> alternative to
	 * {@link #currentTenantId()} — it avoids allocating any {@link java.util.Optional}
	 * objects and is intended for hot-path callers such as the tenant-aware DataSource
	 * router which invokes this once per JDBC {@code getConnection()} call. At 10k
	 * concurrent users that corresponds to millions of calls per second.
	 *
	 * @return the tenant ID string, or {@code null} when no tenant is bound
	 */
	public static String peekTenantId() {
		TenantDetails tenant = CONTEXT.get();
		return (tenant != null) ? tenant.tenantId() : null;
	}

	// -------------------------------------------------------------------------
	// Cross-tenant guard
	// -------------------------------------------------------------------------

	/**
	 * Verifies that a caller-supplied tenant id matches the tenant bound to the current thread.
	 *
	 * <p>Tenant-scoped services must call this before using a {@code tenantId} argument to filter
	 * or address data: the argument is only a filter value, so without this check a caller can
	 * reach another tenant's rows simply by passing a different id.</p>
	 *
	 * <ul>
	 *   <li>A tenant is bound and the id matches — returns normally.</li>
	 *   <li>A tenant is bound and the id differs (or is {@code null}) — throws
	 *       {@link com.holonplatform.multitenant.exception.TenantMismatchException}.</li>
	 *   <li>No tenant is bound and the thread is inside
	 *       {@link #runInPlatformScope(Runnable)} / {@link #callInPlatformScope(java.util.function.Supplier)}
	 *       — returns normally: platform-scope callers (tenant registry, onboarding, cross-tenant
	 *       administration, jobs listing tenants) intentionally act on a caller-supplied id with
	 *       no tenant of their own bound.</li>
	 *   <li>No tenant is bound and the thread is <em>not</em> in platform scope — throws
	 *       {@link com.holonplatform.multitenant.exception.TenantContextException}. The old
	 *       behaviour of returning normally here made this guard a no-op for any caller that had
	 *       lost (or never had) a tenant context: they silently trusted whatever {@code tenantId}
	 *       they passed. Failing closed is the only safe answer — background or platform code that
	 *       legitimately has no tenant must say so explicitly with a platform scope or bind the
	 *       tenant with {@link TenantContextTemplate}.</li>
	 * </ul>
	 *
	 * @param tenantId the tenant id supplied by the caller
	 * @throws com.holonplatform.multitenant.exception.TenantContextException when no tenant is
	 *         bound and the current thread is not in platform scope
	 * @throws com.holonplatform.multitenant.exception.TenantMismatchException if a tenant is bound
	 *         and {@code tenantId} does not match it
	 */
	public static void requireMatchingTenant(String tenantId) {
		String bound = peekTenantId();
		if (bound == null) {
			if (isPlatformScope()) {
				return;
			}
			throw new com.holonplatform.multitenant.exception.TenantContextException(
					"No TenantDetails bound to the current thread and no platform scope active — "
						+ "refusing to trust caller-supplied tenantId '" + tenantId + "'. Bind the tenant "
						+ "(TenantContextTemplate) or declare platform scope "
						+ "(TenantContext.callInPlatformScope/runInPlatformScope).");
		}
		if (tenantId == null || !bound.equals(tenantId)) {
			throw new com.holonplatform.multitenant.exception.TenantMismatchException(tenantId, bound);
		}
	}

	// -------------------------------------------------------------------------
	// Platform scope
	// -------------------------------------------------------------------------

	private static final ThreadLocal<Boolean> PLATFORM_SCOPE = new ThreadLocal<>();

	/**
	 * Returns {@code true} while the current thread is inside {@link #runInPlatformScope(Runnable)}
	 * or {@link #callInPlatformScope(java.util.function.Supplier)}.
	 *
	 * <p>The tenant-aware DataSource uses this marker to decide whether a request for a connection
	 * with no tenant bound is legitimate platform-schema access (sign-up, onboarding, tenant
	 * administration) or a lost tenant context, which must fail instead of silently reading the
	 * platform schema.</p>
	 */
	public static boolean isPlatformScope() {
		return Boolean.TRUE.equals(PLATFORM_SCOPE.get());
	}

	/**
	 * Runs {@code action} in platform scope: the marker is set for the duration of the call and
	 * the previous state is restored afterwards, so nesting is safe.
	 */
	public static void runInPlatformScope(Runnable action) {
		Boolean previous = PLATFORM_SCOPE.get();
		PLATFORM_SCOPE.set(Boolean.TRUE);
		try {
			action.run();
		} finally {
			if (previous == null) {
				PLATFORM_SCOPE.remove();
			} else {
				PLATFORM_SCOPE.set(previous);
			}
		}
	}

	/**
	 * Calls {@code action} in platform scope and returns its result. See
	 * {@link #runInPlatformScope(Runnable)}.
	 */
	public static <T> T callInPlatformScope(java.util.function.Supplier<T> action) {
		Boolean previous = PLATFORM_SCOPE.get();
		PLATFORM_SCOPE.set(Boolean.TRUE);
		try {
			return action.get();
		} finally {
			if (previous == null) {
				PLATFORM_SCOPE.remove();
			} else {
				PLATFORM_SCOPE.set(previous);
			}
		}
	}
}


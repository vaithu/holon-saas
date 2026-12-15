package com.holonplatform.multitenant.exception;

/**
 * Thrown when a tenant-scoped operation is invoked with a tenant id that does not match the
 * tenant currently bound to {@link com.holonplatform.multitenant.TenantContext}.
 *
 * <p>Tenant-scoped services must never trust a caller-supplied tenant id: the id is only a
 * filter value, and a mismatch means the caller is trying to reach another tenant's data.
 * Services call {@link com.holonplatform.multitenant.TenantContext#requireMatchingTenant(String)}
 * to enforce this.</p>
 *
 * <p>When <em>no</em> tenant is bound (platform or background code that binds the context
 * explicitly), no mismatch can be detected and no exception is thrown — see
 * {@code TenantContext#requireMatchingTenant(String)}.</p>
 */
public class TenantMismatchException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private final String requestedTenantId;
	private final String boundTenantId;

	public TenantMismatchException(String requestedTenantId, String boundTenantId) {
		super("Tenant id '" + requestedTenantId + "' does not match the tenant bound to the current thread ('"
				+ boundTenantId + "') — cross-tenant access is not allowed");
		this.requestedTenantId = requestedTenantId;
		this.boundTenantId = boundTenantId;
	}

	/** The tenant id supplied by the caller. */
	public String getRequestedTenantId() {
		return requestedTenantId;
	}

	/** The tenant id bound to the current thread. */
	public String getBoundTenantId() {
		return boundTenantId;
	}
}

package com.holonplatform.multitenant.data;

/**
 * Thrown when the per-tenant pool registry refuses to open another pool because the configured
 * global connection budget would be exceeded.
 *
 * <p>The budget protects the database's {@code max_connections}: a registry that keeps opening
 * pools until the server starts refusing connections turns one tenant's traffic spike into an
 * outage for every tenant. Refusing the new pool fails that one tenant loudly instead of failing
 * all of them quietly, which is why this is an exception rather than a warning.
 *
 * <p>It extends {@link TenantDataSourceCreationException} so callers that already treat a failed
 * pool creation as a tenant-scoped, retryable error keep working unchanged.
 */
public class TenantConnectionBudgetExceededException extends TenantDataSourceCreationException {

	private static final long serialVersionUID = 1L;

	public TenantConnectionBudgetExceededException(String tenantId, String message) {
		super(tenantId, message);
	}
}

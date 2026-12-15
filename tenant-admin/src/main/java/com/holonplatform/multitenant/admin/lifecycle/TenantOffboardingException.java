package com.holonplatform.multitenant.admin.lifecycle;

/**
 * Thrown when an offboarding/termination step cannot complete.
 *
 * <p>Failures are deliberately loud: a termination that could not export, purge or drop the
 * tenant schema must leave the recorded lifecycle state in a resumable state and surface the
 * problem instead of reporting success and abandoning the tenant half-processed.
 */
public class TenantOffboardingException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private final String tenantId;

	public TenantOffboardingException(String tenantId, String message) {
		super(message);
		this.tenantId = tenantId;
	}

	public TenantOffboardingException(String tenantId, String message, Throwable cause) {
		super(message, cause);
		this.tenantId = tenantId;
	}

	public String getTenantId() {
		return tenantId;
	}
}

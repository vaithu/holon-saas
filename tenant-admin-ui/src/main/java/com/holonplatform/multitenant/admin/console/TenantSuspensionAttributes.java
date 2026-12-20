package com.holonplatform.multitenant.admin.console;

/**
 * Attribute keys under which a reversible suspension is recorded on the tenant record.
 *
 * <p>{@code TenantAdminService.suspend} only flips the status, and the console requires a reason
 * for an action that takes a tenant out of service. The reason is therefore written next to the
 * status it explains, and cleared again when the tenant is activated.
 */
public final class TenantSuspensionAttributes {

	/** Free-text reason given by the operator. */
	public static final String REASON = "suspension.reason";

	/** When the suspension was recorded (ISO-8601 instant). */
	public static final String AT = "suspension.at";

	private TenantSuspensionAttributes() {
	}
}

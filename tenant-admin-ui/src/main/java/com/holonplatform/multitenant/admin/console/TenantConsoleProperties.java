package com.holonplatform.multitenant.admin.console;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration of the tenant administration console.
 *
 * <p>The module is inert until the application names its layout: the console contributes views,
 * never a shell of its own, so without {@link #getLayout()} no route is registered and no screen
 * exists.
 */
@ConfigurationProperties(prefix = "holon.tenant.console")
public class TenantConsoleProperties {

	/** Whether the console registers its routes. Turned off to remove the screens without dropping the dependency. */
	private boolean enabled = true;

	/**
	 * Fully-qualified name of the application's {@code RouterLayout}. Every console view is
	 * routed into it, so the application keeps its own shell, navigation and access rules.
	 */
	private String layout;

	/** Route prefix of the console screens: {@code <base-path>}, {@code <base-path>/new}, {@code <base-path>/:id}. */
	private String basePath = "tenants";

	/** Rows per page of the desktop list. */
	private int pageSize = 25;

	/**
	 * Whether an operator may change a tenant's plan from the console. The action is still
	 * authorized (it asks the console authorizer) and still refused when billing cannot price the
	 * change; this only removes the action for deployments that keep plan changes to tenant admins.
	 */
	private boolean planChangeEnabled = true;

	/**
	 * How many of the newest audit entries the audit tab shows. The trail is paged in the
	 * database; the export always contains every entry.
	 */
	private int auditPageSize = 50;

	public boolean isEnabled() {
		return enabled;
	}

	public void setEnabled(boolean enabled) {
		this.enabled = enabled;
	}

	public String getLayout() {
		return layout;
	}

	public void setLayout(String layout) {
		this.layout = layout;
	}

	public String getBasePath() {
		return basePath;
	}

	public void setBasePath(String basePath) {
		this.basePath = basePath;
	}

	public int getPageSize() {
		return pageSize;
	}

	public void setPageSize(int pageSize) {
		this.pageSize = pageSize;
	}

	public boolean isPlanChangeEnabled() {
		return planChangeEnabled;
	}

	public void setPlanChangeEnabled(boolean planChangeEnabled) {
		this.planChangeEnabled = planChangeEnabled;
	}

	public int getAuditPageSize() {
		return auditPageSize;
	}

	public void setAuditPageSize(int auditPageSize) {
		this.auditPageSize = auditPageSize;
	}
}

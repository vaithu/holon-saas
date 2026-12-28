package com.holonplatform.multitenant.admin.console;

import com.holonplatform.multitenant.config.ConfigurationChecks;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration of the tenant administration console.
 *
 * <p>The module is inert until the application names its layout: the console contributes views,
 * never a shell of its own, so without {@link #getLayout()} no route is registered and no screen
 * exists.
 */
@ConfigurationProperties(prefix = "holon.tenant.console")
public class TenantConsoleProperties implements InitializingBean {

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

	/**
	 * How many of the newest invoices the subscription tab shows. Invoices are paged in the
	 * database; the tab shows one bounded page and says so.
	 */
	private int invoicePageSize = 25;

	/**
	 * Whether the console ships its own operator sign-in: a sign-in view, a sign-out view and -
	 * when the application declares no {@code SecurityFilterChain} of its own - a filter chain that
	 * requires an authenticated caller.
	 *
	 * <p>Off by default, like everything else this module adds: an application that authenticates
	 * operators its own way (SSO, a gateway, its own login view) must not find a second login
	 * screen on its classpath. Authorization is not affected either way - it stays with the console
	 * authorizer, which asks the platform's {@code TenantAdminAuthorizer}.
	 */
	private boolean signInEnabled = false;

	/** Route of the sign-in view. It is registered outside the application's layout on purpose. */
	private String signInPath = "login";

	/** Route of the sign-out view. */
	private String signOutPath = "sign-out";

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

	public int getInvoicePageSize() {
		return invoicePageSize;
	}

	public void setInvoicePageSize(int invoicePageSize) {
		this.invoicePageSize = invoicePageSize;
	}

	public boolean isSignInEnabled() {
		return signInEnabled;
	}

	public void setSignInEnabled(boolean signInEnabled) {
		this.signInEnabled = signInEnabled;
	}

	public String getSignInPath() {
		return signInPath;
	}

	public void setSignInPath(String signInPath) {
		this.signInPath = signInPath;
	}

	public String getSignOutPath() {
		return signOutPath;
	}

	public void setSignOutPath(String signOutPath) {
		this.signOutPath = signOutPath;
	}

	/**
	 * Fails startup when a bound value cannot work.
	 *
	 * <p>Every page size here bounds a database page: zero or a negative value would ask the
	 * datastore for an empty or inverted page and the screen would show nothing, with no error
	 * anywhere. A blank route would register no route at all, which reads as "the console is not
	 * installed" rather than "the route is misconfigured".
	 *
	 * <p>{@code layout} is deliberately not required: a console with no layout is inert by design,
	 * which is how an application that does not use it keeps the dependency.
	 */
	public void validate() {
		ConfigurationChecks.requireNotBlank(basePath, "holon.tenant.console.base-path");
		ConfigurationChecks.requirePositive(pageSize, "holon.tenant.console.page-size");
		ConfigurationChecks.requirePositive(auditPageSize, "holon.tenant.console.audit-page-size");
		ConfigurationChecks.requirePositive(invoicePageSize, "holon.tenant.console.invoice-page-size");
		if (signInEnabled) {
			ConfigurationChecks.requireNotBlank(signInPath, "holon.tenant.console.sign-in-path");
			ConfigurationChecks.requireNotBlank(signOutPath, "holon.tenant.console.sign-out-path");
		}
	}

	@Override
	public void afterPropertiesSet() {
		validate();
	}
}

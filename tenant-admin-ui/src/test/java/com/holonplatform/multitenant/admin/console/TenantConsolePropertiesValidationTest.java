package com.holonplatform.multitenant.admin.console;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The configuration rules {@link TenantConsoleProperties} enforces at startup. The console is
 * inert without a layout, so a missing layout must stay valid — that is how an application that
 * does not use the console keeps the dependency.
 */
class TenantConsolePropertiesValidationTest {

	@Test
	void theShippedDefaultsAreValid_andNoLayoutIsRequired() {
		TenantConsoleProperties properties = new TenantConsoleProperties();

		assertThat(properties.getLayout()).isNull();
		assertThatCode(properties::validate).doesNotThrowAnyException();
	}

	@Test
	void aBlankRouteIsRejected() {
		TenantConsoleProperties properties = new TenantConsoleProperties();
		properties.setBasePath("  ");

		assertThatThrownBy(properties::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.console.base-path");
	}

	@Test
	void everyPageSizeMustBePositive() {
		TenantConsoleProperties list = new TenantConsoleProperties();
		list.setPageSize(0);
		assertThatThrownBy(list::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.console.page-size");

		TenantConsoleProperties audit = new TenantConsoleProperties();
		audit.setAuditPageSize(-1);
		assertThatThrownBy(audit::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.console.audit-page-size");

		TenantConsoleProperties invoices = new TenantConsoleProperties();
		invoices.setInvoicePageSize(0);
		assertThatThrownBy(invoices::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.console.invoice-page-size");
	}

	@Test
	void theSignInRoutesAreOnlyRequiredWhileSignInIsOn() {
		TenantConsoleProperties off = new TenantConsoleProperties();
		off.setSignInPath("");
		off.setSignOutPath("");
		assertThatCode(off::validate).doesNotThrowAnyException();

		TenantConsoleProperties on = new TenantConsoleProperties();
		on.setSignInEnabled(true);
		on.setSignInPath(" ");
		assertThatThrownBy(on::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.console.sign-in-path");

		on.setSignInPath("login");
		on.setSignOutPath("");
		assertThatThrownBy(on::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.console.sign-out-path");
	}
}
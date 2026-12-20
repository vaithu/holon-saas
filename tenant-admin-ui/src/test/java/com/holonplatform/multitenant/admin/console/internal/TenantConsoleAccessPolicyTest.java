package com.holonplatform.multitenant.admin.console.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;

import com.holonplatform.multitenant.admin.console.TenantConsoleAuthorizer;
import com.iyensoft.vaadin.flow.components.AccessPolicy;

import org.junit.jupiter.api.Test;

/**
 * The console's share of the framework's access policy: the console's own permissions are answered
 * by the console authorizer, and nothing else is taken away from the application.
 */
class TenantConsoleAccessPolicyTest {

	@Test
	void consolePermissionsAreAnsweredByTheAuthorizer() {
		List<String> asked = new ArrayList<>();
		TenantConsoleAuthorizer authorizer = asked::add;
		AccessPolicy policy = new TenantConsoleAccessPolicy(AccessPolicy.allowAll(), authorizer, "tenants");

		assertThat(policy.isPermitted("tenants:READ")).isTrue();
		assertThat(policy.isPermitted("tenants:CREATE")).isTrue();
		assertThat(asked).containsExactly("console.read", "console.create");
	}

	@Test
	void aRefusalFromTheAuthorizerDeniesThePermission() {
		TenantConsoleAuthorizer authorizer = operation -> {
			throw new SecurityException("denied");
		};
		AccessPolicy policy = new TenantConsoleAccessPolicy(AccessPolicy.allowAll(), authorizer, "tenants");

		assertThat(policy.isPermitted("tenants:READ")).isFalse();
		assertThat(policy.permits("tenants:READ")).isFalse();
	}

	@Test
	void theApplicationsOwnPermissionsKeepTheirOwnAnswer() {
		AccessPolicy application = permission -> "invoices:READ".equals(permission);
		AccessPolicy policy = new TenantConsoleAccessPolicy(application, operation -> {
		}, "tenants");

		assertThat(policy.isPermitted("invoices:READ")).isTrue();
		assertThat(policy.isPermitted("invoices:DELETE")).isFalse();
		// A permission without an action is not the console's.
		assertThat(policy.isPermitted("tenants")).isFalse();
	}

	@Test
	void theDenyAllAuthorizerRefusesEverything() {
		assertThatThrownBy(() -> TenantConsoleAuthorizer.denyAll().authorize("console.read"))
				.isInstanceOf(SecurityException.class);
	}
}

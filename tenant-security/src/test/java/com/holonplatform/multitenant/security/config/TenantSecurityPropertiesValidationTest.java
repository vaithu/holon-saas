package com.holonplatform.multitenant.security.config;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The configuration rules {@link TenantSecurityProperties} enforces at startup. The exempt-path
 * list is the one place this module opens by configuration, so a pattern that matches nothing is
 * refused rather than silently leaving the path rejected with 403.
 */
class TenantSecurityPropertiesValidationTest {

	@Test
	void theShippedDefaultsAreValid() {
		assertThatCode(() -> new TenantSecurityProperties().validate()).doesNotThrowAnyException();
	}

	@Test
	void aBlankExemptPathIsRejected() {
		TenantSecurityProperties properties = new TenantSecurityProperties();
		properties.setIsolationExemptPaths(Arrays.asList("/actuator/**", " "));

		assertThatThrownBy(properties::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.security.isolation-exempt-paths");
	}

	@Test
	void anEmptyExemptPathListIsValid() {
		TenantSecurityProperties properties = new TenantSecurityProperties();
		properties.setIsolationExemptPaths(List.of());

		assertThatCode(properties::validate).doesNotThrowAnyException();
	}
}
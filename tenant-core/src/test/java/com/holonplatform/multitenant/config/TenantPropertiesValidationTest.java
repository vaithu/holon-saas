package com.holonplatform.multitenant.config;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The configuration rules {@link TenantProperties} and {@link EntityValidationProperties} enforce
 * at startup: the shipped defaults must stay valid, a value that cannot work must fail with the
 * property name in the message, and a value that is only wrong for the strategy in use must not
 * fail a deployment that does not use it.
 */
class TenantPropertiesValidationTest {

	@Test
	void theShippedDefaultsAreValid() {
		assertThatCode(() -> new TenantProperties().validate()).doesNotThrowAnyException();
		assertThatCode(() -> new EntityValidationProperties().validate()).doesNotThrowAnyException();
	}

	@Test
	void aStrategyThatReadsANameRequiresIt() {
		TenantProperties header = new TenantProperties();
		header.setStrategy(TenantProperties.ResolutionStrategy.HEADER);
		header.setHeaderName("  ");
		assertThatThrownBy(header::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.header-name");

		TenantProperties path = new TenantProperties();
		path.setStrategy(TenantProperties.ResolutionStrategy.PATH);
		path.setPathPrefix("");
		assertThatThrownBy(path::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.path-prefix");

		TenantProperties jwt = new TenantProperties();
		jwt.setStrategy(TenantProperties.ResolutionStrategy.JWT);
		jwt.setJwtClaim(null);
		assertThatThrownBy(jwt::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.jwt-claim");
	}

	@Test
	void compositeRequiresEveryNameItTries() {
		TenantProperties composite = new TenantProperties();
		composite.setStrategy(TenantProperties.ResolutionStrategy.COMPOSITE);
		composite.setHeaderName(" ");
		assertThatThrownBy(composite::validate).hasMessageContaining("holon.tenant.header-name");

		composite.setHeaderName("X-Org-ID");
		composite.setPathPrefix(" ");
		assertThatThrownBy(composite::validate).hasMessageContaining("holon.tenant.path-prefix");
	}

	@Test
	void aStrategyThatDoesNotReadANameIgnoresIt() {
		TenantProperties subdomain = new TenantProperties();
		subdomain.setHeaderName("");
		subdomain.setPathPrefix("");
		subdomain.setJwtClaim("");

		assertThatCode(subdomain::validate).doesNotThrowAnyException();
	}

	@Test
	void aMissingStrategyIsRejected() {
		TenantProperties properties = new TenantProperties();
		properties.setStrategy(null);

		assertThatThrownBy(properties::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.strategy");
	}

	@Test
	void aBlankIgnoredPathIsRejected() {
		TenantProperties properties = new TenantProperties();
		properties.setIgnoredPaths(Arrays.asList("/actuator/**", " "));

		assertThatThrownBy(properties::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.ignored-paths");
	}

	@Test
	void aNonPositiveDetailsCacheTtlIsRejectedOnlyWhileTheCacheIsOn() {
		TenantProperties caching = new TenantProperties();
		caching.setDetailsCacheTtlMs(0L);
		assertThatThrownBy(caching::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.details-cache-ttl-ms");

		TenantProperties notCaching = new TenantProperties();
		notCaching.setDetailsCacheEnabled(false);
		notCaching.setDetailsCacheTtlMs(0L);
		assertThatCode(notCaching::validate).doesNotThrowAnyException();
	}

	@Test
	void aBlankAcknowledgedEntityPropertyIsRejected() {
		EntityValidationProperties properties = new EntityValidationProperties();
		properties.setAcknowledgedProperties(Arrays.asList("com.acme.Order#total", " "));

		assertThatThrownBy(properties::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.entity-validation.acknowledged-properties");
	}

	@Test
	void anEmptyAcknowledgementListIsValid() {
		EntityValidationProperties properties = new EntityValidationProperties();
		properties.setAcknowledgedProperties(List.of());

		assertThatCode(properties::validate).doesNotThrowAnyException();
	}
}
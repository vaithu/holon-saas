package com.holonplatform.multitenant.plan;

import com.holonplatform.multitenant.TenantFeature;
import com.holonplatform.multitenant.TenantPlan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.*;

class DefaultPlanCatalogueTest {

	@Test
	@DisplayName("withTenantPlanDefaults mirrors TenantPlan default features")
	void defaultsMirrorTenantPlan() {
		DefaultPlanCatalogue catalogue = DefaultPlanCatalogue.withTenantPlanDefaults();

		for (TenantPlan plan : TenantPlan.values()) {
			PlanDefinition definition = catalogue.resolvePlan(null, plan);
			assertThat(definition.plan()).isEqualTo(plan);
			assertThat(definition.features()).isEqualTo(plan.defaultFeatures());
		}
		assertThat(catalogue.resolvePlan(null, TenantPlan.PROFESSIONAL)
				.includesFeature(TenantFeature.ADVANCED_REPORTS.key())).isTrue();
		assertThat(catalogue.resolvePlan(null, TenantPlan.FREE)
				.includesFeature(TenantFeature.API_ACCESS.key())).isFalse();
	}

	@Test
	@DisplayName("missing quota/rate-limit keys return empty rather than unlimited")
	void missingKeysFailClosed() {
		DefaultPlanCatalogue catalogue = DefaultPlanCatalogue.withTenantPlanDefaults();

		assertThat(catalogue.quotaLimit("acme", TenantPlan.ENTERPRISE, "seats")).isEmpty();
		assertThat(catalogue.rateLimit("acme", TenantPlan.ENTERPRISE, "api.per_minute")).isEmpty();
		assertThat(catalogue.isFeatureIncluded("acme", TenantPlan.ENTERPRISE, "not.a.feature")).isFalse();
	}

	@Test
	@DisplayName("configured plan values are exposed through the catalogue")
	void configuredQuotasAndLimits() {
		DefaultPlanCatalogue catalogue = DefaultPlanCatalogue.withTenantPlanDefaults();
		catalogue.setPlan(PlanDefinition.builder(TenantPlan.STARTER)
				.displayName("Starter")
				.feature(TenantFeature.API_ACCESS.key())
				.quota("seats", 5)
				.rateLimit("api.per_minute", 60)
				.build());

		assertThat(catalogue.findPlan(TenantPlan.STARTER)).isPresent()
				.get().satisfies(definition -> {
					assertThat(definition.displayName()).isEqualTo("Starter");
					assertThat(definition.quotas()).containsEntry("seats", 5L);
					assertThat(definition.rateLimits()).containsEntry("api.per_minute", 60L);
				});
		assertThat(catalogue.quotaLimit("acme", TenantPlan.STARTER, "seats")).contains(5L);
		assertThat(catalogue.rateLimit("acme", TenantPlan.STARTER, "api.per_minute")).contains(60L);
	}

	@Test
	@DisplayName("per-tenant overrides add/remove features and override quotas and limits")
	void tenantOverrides() {
		DefaultPlanCatalogue catalogue = DefaultPlanCatalogue.withTenantPlanDefaults();
		catalogue.setPlan(PlanDefinition.builder(TenantPlan.STARTER)
				.features(TenantPlan.STARTER.defaultFeatures())
				.quota("seats", 5)
				.rateLimit("api.per_minute", 60)
				.build());
		catalogue.setTenantOverride("acme", TenantPlanOverride.builder()
				.addFeature(TenantFeature.WHITE_LABEL.key())
				.removeFeature(TenantFeature.API_ACCESS.key())
				.quota("seats", 50)
				.rateLimit("api.per_minute", 600)
				.build());

		PlanDefinition effective = catalogue.resolvePlan("acme", TenantPlan.STARTER);
		assertThat(effective.includesFeature(TenantFeature.WHITE_LABEL.key())).isTrue();
		assertThat(effective.includesFeature(TenantFeature.API_ACCESS.key())).isFalse();
		assertThat(effective.quota("seats")).contains(50L);
		assertThat(effective.rateLimit("api.per_minute")).contains(600L);

		// Base plan for another tenant is unaffected.
		PlanDefinition other = catalogue.resolvePlan("other", TenantPlan.STARTER);
		assertThat(other.includesFeature(TenantFeature.API_ACCESS.key())).isTrue();
		assertThat(other.quota("seats")).contains(5L);
	}

	@Test
	@DisplayName("unknown plan resolves to an empty definition; findPlan is empty")
	void unknownPlanFailsClosed() {
		DefaultPlanCatalogue catalogue = new DefaultPlanCatalogue();

		assertThat(catalogue.findPlan(TenantPlan.ENTERPRISE)).isEmpty();
		PlanDefinition resolved = catalogue.resolvePlan("acme", TenantPlan.ENTERPRISE);
		assertThat(resolved.features()).isEmpty();
		assertThat(resolved.quotas()).isEmpty();
		assertThat(resolved.rateLimits()).isEmpty();
	}

	@Test
	@DisplayName("removing a tenant override restores plan defaults")
	void removeTenantOverride() {
		DefaultPlanCatalogue catalogue = DefaultPlanCatalogue.withTenantPlanDefaults();
		catalogue.setTenantOverride("acme", TenantPlanOverride.builder()
				.addFeature("custom.feature").build());
		assertThat(catalogue.isFeatureIncluded("acme", TenantPlan.FREE, "custom.feature")).isTrue();

		catalogue.removeTenantOverride("acme");
		assertThat(catalogue.isFeatureIncluded("acme", TenantPlan.FREE, "custom.feature")).isFalse();
	}

	@Test
	@DisplayName("constructor copies supplied maps")
	void mapConstructor() {
		PlanDefinition premium = PlanDefinition.builder(TenantPlan.ENTERPRISE)
				.displayName("Enterprise")
				.feature(TenantFeature.SSO.key())
				.quota("seats", 1000)
				.build();
		DefaultPlanCatalogue catalogue = new DefaultPlanCatalogue(
				Map.of(TenantPlan.ENTERPRISE, premium),
				Map.of("acme", TenantPlanOverride.builder().quota("seats", 2000).build()));

		assertThat(catalogue.quotaLimit("acme", TenantPlan.ENTERPRISE, "seats")).contains(2000L);
		assertThat(catalogue.quotaLimit("beta", TenantPlan.ENTERPRISE, "seats")).contains(1000L);
		assertThat(catalogue.findPlan(TenantPlan.FREE)).isEmpty();
	}
}

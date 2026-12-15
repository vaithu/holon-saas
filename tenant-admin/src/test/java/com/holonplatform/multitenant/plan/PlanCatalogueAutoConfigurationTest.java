package com.holonplatform.multitenant.plan;

import com.holonplatform.multitenant.TenantPlan;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

class PlanCatalogueAutoConfigurationTest {

	private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
			.withConfiguration(AutoConfigurations.of(PlanCatalogueAutoConfiguration.class));

	@Test
	void registersDefaultCatalogueWhenMissing() {
		contextRunner.run(context -> {
			assertThat(context).hasSingleBean(PlanCatalogue.class);
			assertThat(context.getBean(PlanCatalogue.class)).isInstanceOf(DefaultPlanCatalogue.class);
			assertThat(context.getBean(PlanCatalogue.class)
					.isFeatureIncluded(null, TenantPlan.PROFESSIONAL, "ADVANCED_REPORTS")).isTrue();
		});
	}

	@Test
	void backsOffWhenCustomCataloguePresent() {
		contextRunner.withUserConfiguration(CustomCatalogueConfig.class).run(context -> {
			assertThat(context).hasSingleBean(PlanCatalogue.class);
			assertThat(context.getBean(PlanCatalogue.class)).isSameAs(context.getBean("customCatalogue"));
		});
	}

	@Configuration(proxyBeanMethods = false)
	static class CustomCatalogueConfig {
		@Bean
		PlanCatalogue customCatalogue() {
			return new DefaultPlanCatalogue();
		}
	}
}

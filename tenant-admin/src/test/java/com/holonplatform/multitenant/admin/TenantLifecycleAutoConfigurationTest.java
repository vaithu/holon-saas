package com.holonplatform.multitenant.admin;

import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.admin.internal.TenantDetailsDatastoreHelper;
import com.holonplatform.multitenant.admin.internal.TenantLifecycleStore;
import com.holonplatform.multitenant.admin.lifecycle.TenantLifecycleAutoConfiguration;
import com.holonplatform.multitenant.admin.lifecycle.TenantLifecycleProperties;
import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingReaper;
import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingReconciler;
import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingService;
import com.holonplatform.multitenant.admin.lifecycle.export.TenantDataExporter;
import com.holonplatform.multitenant.admin.service.TenantAdminAuthorizer;
import com.holonplatform.multitenant.admin.service.TenantAdminService;
import com.holonplatform.multitenant.lifecycle.TenantCacheInvalidationPublisher;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TenantLifecycleAutoConfigurationTest {

	private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
			.withConfiguration(AutoConfigurations.of(
					TenantAdminAutoConfiguration.class,
					TenantLifecycleAutoConfiguration.class))
			.withUserConfiguration(BaseConfig.class);

	@Test
	@DisplayName("registers lifecycle store, service, reconciler, reaper, exporters and invalidation hook")
	void registersLifecycleBeans() {
		contextRunner.run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context).hasSingleBean(TenantAdminService.class);
			assertThat(context).hasSingleBean(TenantLifecycleStore.class);
			assertThat(context).hasSingleBean(TenantOffboardingService.class);
			assertThat(context).hasSingleBean(TenantOffboardingReconciler.class);
			assertThat(context).hasSingleBean(TenantOffboardingReaper.class);
			assertThat(context).hasBean("jsonlTenantDataExporter");
			assertThat(context).hasBean("csvTenantDataExporter");
			assertThat(context).hasSingleBean(TenantCacheInvalidationPublisher.class);
			assertThat(context).hasSingleBean(
					com.holonplatform.multitenant.admin.internal.TenantCacheInvalidationListener.class);
		});
	}

	@Test
	@DisplayName("a custom TenantDataExporter replaces the built-in JSONL/CSV exporters")
	void customExporterReplacesBuiltIns() {
		contextRunner.withUserConfiguration(CustomExporterConfig.class).run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context).doesNotHaveBean("jsonlTenantDataExporter");
			assertThat(context).doesNotHaveBean("csvTenantDataExporter");
			assertThat(context).hasSingleBean(TenantDataExporter.class);
		});
	}

	@Test
	@DisplayName("the reaper can be disabled with holon.tenant.lifecycle.reaper.enabled=false")
	void reaperCanBeDisabled() {
		contextRunner.withPropertyValues("holon.tenant.lifecycle.reaper.enabled=false").run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context).doesNotHaveBean(TenantOffboardingReaper.class);
			assertThat(context).hasSingleBean(TenantOffboardingService.class);
		});
	}

	@Test
	@DisplayName("disposition participant properties default to fail closed and bind when overridden")
	void dispositionPropertiesBind() {
		contextRunner.run(context -> {
			TenantLifecycleProperties props = context.getBean(TenantLifecycleProperties.class);
			assertThat(props.isAnonymiseRequired()).isTrue();
			assertThat(props.isPurgeRequired()).isTrue();
		});
		contextRunner.withPropertyValues(
				"holon.tenant.lifecycle.anonymise-required=false",
				"holon.tenant.lifecycle.purge-required=false").run(context -> {
			TenantLifecycleProperties props = context.getBean(TenantLifecycleProperties.class);
			assertThat(props.isAnonymiseRequired()).isFalse();
			assertThat(props.isPurgeRequired()).isFalse();
		});
	}

	@Configuration(proxyBeanMethods = false)
	static class BaseConfig {

		@Bean
		TenantAdminAuthorizer tenantAdminAuthorizer() {
			return operation -> { };
		}

		@Bean
		TenantDetailsDatastoreHelper tenantDetailsDatastoreHelper() {
			TenantDetailsDatastoreHelper helper = mock(TenantDetailsDatastoreHelper.class);
			when(helper.findById(anyString())).thenReturn(Optional.empty());
			when(helper.findAll()).thenReturn(java.util.List.of());
			return helper;
		}

		@Bean
		TenantDetailsLoader tenantDetailsLoader() {
			return tenantId -> null;
		}
	}

	@Configuration(proxyBeanMethods = false)
	static class CustomExporterConfig {

		@Bean
		TenantDataExporter customExporter() {
			return mock(TenantDataExporter.class);
		}
	}
}

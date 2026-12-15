package com.holonplatform.multitenant.onboarding.config;

import com.holonplatform.multitenant.job.JobLock;
import com.holonplatform.multitenant.job.NoOpJobLock;
import com.holonplatform.multitenant.onboarding.TenantOnboardingService;
import com.holonplatform.multitenant.onboarding.TenantRepository;
import com.holonplatform.multitenant.onboarding.internal.StaleProvisioningReaper;
import com.holonplatform.multitenant.onboarding.internal.TenantLifecycleAuditRecorder;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Integration tests for {@link TenantProvisioningReaperAutoConfiguration}.
 */
class TenantProvisioningReaperAutoConfigurationTest {

	private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
			.withConfiguration(AutoConfigurations.of(TenantProvisioningReaperAutoConfiguration.class))
			.withUserConfiguration(BaseConfig.class);

	@Test
	void registersReaperAuditRecorderAndFallbackJobLock() {
		contextRunner.run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context).hasSingleBean(StaleProvisioningReaper.class);
			assertThat(context).hasSingleBean(TenantLifecycleAuditRecorder.class);
			assertThat(context).hasSingleBean(OnboardingReaperProperties.class);
			assertThat(context).hasSingleBean(JobLock.class);
			assertThat(context.getBean(JobLock.class)).isInstanceOf(NoOpJobLock.class);
		});
	}

	@Test
	void reaperAndFallbackLockCanBeDisabled() {
		contextRunner
				.withPropertyValues("holon.tenant.onboarding.reaper.enabled=false")
				.run(context -> {
					assertThat(context).hasNotFailed();
					assertThat(context).doesNotHaveBean(StaleProvisioningReaper.class);
					// The audit recorder and the fallback lock are independent of the reaper switch.
					assertThat(context).hasSingleBean(TenantLifecycleAuditRecorder.class);
				});
	}

	@Test
	void customJobLockReplacesTheFallback() {
		contextRunner.withUserConfiguration(CustomLockConfig.class).run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context).hasSingleBean(JobLock.class);
			assertThat(context.getBean(JobLock.class)).isInstanceOf(CustomLockConfig.DistributedLock.class);
			assertThat(context).hasSingleBean(StaleProvisioningReaper.class);
		});
	}

	@Test
	void customReaperBeanBacksOffTheAutoConfiguredOne() {
		contextRunner.withUserConfiguration(CustomReaperConfig.class).run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context).hasSingleBean(StaleProvisioningReaper.class);
			assertThat(context.getBean(StaleProvisioningReaper.class))
					.isSameAs(CustomReaperConfig.INSTANCE);
		});
	}

	@Test
	void bindsReaperProperties() {
		contextRunner
				.withPropertyValues(
						"holon.tenant.onboarding.reaper.enabled=true",
						"holon.tenant.onboarding.reaper.fixed-delay-ms=15000",
						"holon.tenant.onboarding.reaper.stale-after=PT5M",
						"holon.tenant.onboarding.reaper.abandon-after=PT2H",
						"holon.tenant.onboarding.reaper.lease=PT1M")
				.run(context -> {
					OnboardingReaperProperties properties = context.getBean(OnboardingReaperProperties.class);
					assertThat(properties.isEnabled()).isTrue();
					assertThat(properties.getFixedDelayMs()).isEqualTo(15_000L);
					assertThat(properties.getStaleAfter()).isEqualTo(Duration.ofMinutes(5));
					assertThat(properties.getAbandonAfter()).isEqualTo(Duration.ofHours(2));
					assertThat(properties.getLease()).isEqualTo(Duration.ofMinutes(1));
				});
	}

	@Configuration(proxyBeanMethods = false)
	static class BaseConfig {

		@Bean
		TenantOnboardingService tenantOnboardingService() {
			return mock(TenantOnboardingService.class);
		}

		@Bean
		TenantRepository tenantRepository() {
			return mock(TenantRepository.class);
		}
	}

	@Configuration(proxyBeanMethods = false)
	static class CustomLockConfig {

		@Bean
		JobLock jobLock() {
			return new DistributedLock();
		}

		static class DistributedLock implements JobLock {

			@Override
			public java.util.Optional<JobLockHandle> tryAcquire(String lockName, Duration lease) {
				return java.util.Optional.empty();
			}

			@Override
			public boolean isDistributed() {
				return true;
			}
		}
	}

	@Configuration(proxyBeanMethods = false)
	static class CustomReaperConfig {

		static final StaleProvisioningReaper INSTANCE = mock(StaleProvisioningReaper.class);

		@Bean
		StaleProvisioningReaper staleProvisioningReaper() {
			return INSTANCE;
		}
	}
}

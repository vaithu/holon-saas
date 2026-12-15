package com.holonplatform.multitenant.audit.config;

import com.holonplatform.multitenant.audit.AuditErasureService;
import com.holonplatform.multitenant.audit.AuditExportService;
import com.holonplatform.multitenant.audit.AuditIntegrityService;
import com.holonplatform.multitenant.audit.AuditRetentionService;
import com.holonplatform.multitenant.audit.CriticalAuditNotifier;
import com.holonplatform.multitenant.audit.TenantAuditService;
import com.holonplatform.multitenant.audit.internal.AuditEntryDatastoreHelper;
import com.holonplatform.multitenant.audit.internal.AuditRetentionJob;
import com.holonplatform.multitenant.audit.internal.LoggingCriticalAuditNotifier;
import com.holonplatform.multitenant.job.JobLock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Auto-configuration tests for the operations beans added to
 * {@link TenantAuditAutoConfiguration}.
 */
class TenantAuditAutoConfigurationOperationsTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TenantAuditAutoConfiguration.class))
            .withUserConfiguration(HelperConfig.class);

    @Test
    @DisplayName("the audit hardening services and the default notifier are registered")
    void autoConfig_registersHardeningServices() {
        contextRunner.run(ctx -> {
            assertThat(ctx).hasSingleBean(CriticalAuditNotifier.class);
            assertThat(ctx.getBean(CriticalAuditNotifier.class))
                    .isInstanceOf(LoggingCriticalAuditNotifier.class);
            assertThat(ctx).hasSingleBean(AuditIntegrityService.class);
            assertThat(ctx).hasSingleBean(AuditExportService.class);
            assertThat(ctx).hasSingleBean(AuditErasureService.class);
            assertThat(ctx).hasSingleBean(AuditRetentionService.class);
        });
    }

    @Test
    @DisplayName("the retention job is registered only when a JobLock bean exists")
    void autoConfig_retentionJobRequiresJobLock() {
        contextRunner.run(ctx ->
                assertThat(ctx).doesNotHaveBean(AuditRetentionJob.class));

        contextRunner
                .withUserConfiguration(JobLockConfig.class)
                .run(ctx -> assertThat(ctx).hasSingleBean(AuditRetentionJob.class));
    }

    @Test
    @DisplayName("the retention schedule stays off unless explicitly enabled")
    void autoConfig_retentionSchedulerIsOptIn() {
        contextRunner
                .withUserConfiguration(JobLockConfig.class)
                .run(ctx -> assertThat(ctx).doesNotHaveBean("auditRetentionScheduler"));

        contextRunner
                .withUserConfiguration(JobLockConfig.class)
                .withPropertyValues("holon.tenant.audit.retention.enabled=true")
                .run(ctx -> assertThat(ctx).hasBean("auditRetentionScheduler"));
    }

    static class HelperConfig {
        @Bean
        AuditEntryDatastoreHelper auditEntryDatastoreHelper() {
            return mock(AuditEntryDatastoreHelper.class);
        }
    }

    static class JobLockConfig {
        @Bean
        JobLock jobLock() {
            return new JobLock() {
                @Override
                public Optional<JobLockHandle> tryAcquire(String lockName, Duration lease) {
                    return Optional.empty();
                }
            };
        }
    }
}

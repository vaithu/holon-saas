package com.holonplatform.multitenant.job;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies {@link JobLockAutoConfiguration} selection and fail-closed behaviour.
 */
class JobLockAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(JobLockAutoConfiguration.class));

    @Test
    @DisplayName("NOOP is the default and produces a non-distributed lock")
    void defaultIsNoOp() {
        contextRunner.run(ctx -> {
            assertThat(ctx).hasNotFailed();
            JobLock lock = ctx.getBean(JobLock.class);
            assertThat(lock).isInstanceOf(NoOpJobLock.class);
            assertThat(lock.isDistributed()).isFalse();
        });
    }

    @Test
    @DisplayName("JDBC without a JPA EntityManagerFactory fails startup instead of falling back to NOOP")
    void jdbcWithoutJpaFailsClosed() {
        contextRunner.withPropertyValues("holon.tenant.job-lock.type=JDBC")
                .run(ctx -> {
                    assertThat(ctx).hasFailed();
                    assertThat(ctx.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class);
                });
    }

    @Test
    @DisplayName("an unsupported type is rejected")
    void unsupportedTypeIsRejected() {
        contextRunner.withPropertyValues("holon.tenant.job-lock.type=MEMCACHED")
                .run(ctx -> {
                    assertThat(ctx).hasFailed();
                    assertThat(ctx.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalArgumentException.class);
                });
    }
}

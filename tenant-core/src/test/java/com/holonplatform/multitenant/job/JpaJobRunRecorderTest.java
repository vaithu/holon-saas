package com.holonplatform.multitenant.job;

import com.holonplatform.multitenant.HolonSaasRepositoryFactory;
import com.holonplatform.multitenant.TenantContext;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * Tests for {@link JpaJobRunRecorder} against a real Hibernate persistence unit on in-memory H2
 * (no Docker): the first run inserts, later runs replace it and count, a skip never replaces the
 * last executed run, and a failure to write never breaks the job that finished.
 */
class JpaJobRunRecorderTest {

    private static final String JOB = "quota.reconciliation";

    @Test
    @DisplayName("the first run of a job is written; a later run replaces it and is counted")
    void firstRunInsertsAndLaterRunsUpdate() {
        runWithJpa(ctx -> {
            JobRunRecorder recorder = recorder(ctx);
            Instant start = Instant.now().minusSeconds(30);

            recorder.record(JobRun.success(JOB, start, start.plusSeconds(2), 3, "corrected 3 counters"));

            List<JobRunState> states = recorder.latestRuns();
            assertThat(states).hasSize(1);
            JobRunState state = states.get(0);
            assertThat(state.jobName()).isEqualTo(JOB);
            assertThat(state.runs()).isEqualTo(1);
            assertThat(state.failedRuns()).isZero();
            assertThat(state.skips()).isZero();
            assertThat(state.lastRun().outcome()).isEqualTo(JobRunOutcome.SUCCESS);
            assertThat(state.lastRun().items()).isEqualTo(3);
            assertThat(state.lastRun().detail()).isEqualTo("corrected 3 counters");

            Instant later = start.plusSeconds(60);
            recorder.record(JobRun.success(JOB, later, later.plusSeconds(1), 0, "nothing to correct"));

            state = recorder.latestRuns().get(0);
            assertThat(state.runs()).isEqualTo(2);
            assertThat(state.lastRun().items()).isZero();
            assertThat(state.lastRun().detail()).isEqualTo("nothing to correct");
        });
    }

    @Test
    @DisplayName("a run that did not complete cleanly is counted as a failed run")
    void partialAndFailedRunsAreCounted() {
        runWithJpa(ctx -> {
            JobRunRecorder recorder = recorder(ctx);
            Instant start = Instant.now();

            recorder.record(JobRun.partial(JOB, start, start.plusSeconds(1), 2, "2 tenants failed"));
            recorder.record(JobRun.failed(JOB, start, start.plusSeconds(1), "database down"));

            JobRunState state = recorder.latestRuns().get(0);
            assertThat(state.runs()).isEqualTo(2);
            assertThat(state.failedRuns()).isEqualTo(2);
            assertThat(state.lastRun().outcome()).isEqualTo(JobRunOutcome.FAILED);
            assertThat(state.lastRun().detail()).isEqualTo("database down");
        });
    }

    @Test
    @DisplayName("a skip is counted and never replaces the last executed run")
    void skipDoesNotReplaceTheLastRun() {
        runWithJpa(ctx -> {
            JobRunRecorder recorder = recorder(ctx);
            Instant start = Instant.now();

            recorder.record(JobRun.success(JOB, start, start.plusSeconds(1), 5, "corrected 5 counters"));
            recorder.recordSkipped(JOB, start.plusSeconds(60), "held by another instance");

            JobRunState state = recorder.latestRuns().get(0);
            assertThat(state.skips()).isEqualTo(1);
            assertThat(state.runs()).isEqualTo(1);
            assertThat(state.lastRun().items()).isEqualTo(5);
            assertThat(state.lastRun().detail()).isEqualTo("corrected 5 counters");
        });
    }

    @Test
    @DisplayName("a skip for a job that has never run creates no row")
    void skipWithoutARunCreatesNothing() {
        runWithJpa(ctx -> {
            JobRunRecorder recorder = recorder(ctx);

            recorder.recordSkipped(JOB, Instant.now(), "held by another instance");

            assertThat(recorder.latestRuns()).isEmpty();
        });
    }

    @Test
    @DisplayName("a detail longer than the column is cut, not rejected")
    void longDetailIsTruncated() {
        runWithJpa(ctx -> {
            JobRunRecorder recorder = recorder(ctx);
            Instant start = Instant.now();
            String detail = "x".repeat(JobRunEntity.DETAIL_LENGTH + 500);

            recorder.record(JobRun.success(JOB, start, start, 0, detail));

            assertThat(recorder.latestRuns().get(0).lastRun().detail())
                    .hasSize(JobRunEntity.DETAIL_LENGTH);
        });
    }

    @Test
    @DisplayName("a failure to write is swallowed: a job that finished must not fail")
    void writeFailureIsSwallowed() {
        JobRunRepository repository = Mockito.mock(JobRunRepository.class);
        when(repository.updateRun(anyString(), any(), any(), anyString(), anyLong(), any(), anyInt(), any()))
                .thenThrow(new IllegalStateException("database down"));
        when(repository.incrementSkips(anyString())).thenThrow(new IllegalStateException("database down"));

        JobRunRecorder recorder = new JpaJobRunRecorder(repository);
        Instant now = Instant.now();

        assertThatCode(() -> recorder.record(JobRun.success(JOB, now, now, 0, "done")))
                .doesNotThrowAnyException();
        assertThatCode(() -> recorder.recordSkipped(JOB, now, "held by another instance"))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("every statement runs inside platform scope, so the record stays in the platform schema")
    void statementsRunInPlatformScope() {
        JobRunRepository repository = Mockito.mock(JobRunRepository.class);
        AtomicBoolean checked = new AtomicBoolean(false);

        when(repository.updateRun(anyString(), any(), any(), anyString(), anyLong(), any(), anyInt(), any()))
                .thenAnswer(invocation -> {
                    assertThat(TenantContext.isPlatformScope()).isTrue();
                    checked.set(true);
                    return 1;
                });
        when(repository.incrementSkips(anyString())).thenAnswer(invocation -> {
            assertThat(TenantContext.isPlatformScope()).isTrue();
            return 1;
        });
        when(repository.findAllRuns()).thenAnswer(invocation -> {
            assertThat(TenantContext.isPlatformScope()).isTrue();
            return List.of();
        });

        JobRunRecorder recorder = new JpaJobRunRecorder(repository);
        Instant now = Instant.now();
        recorder.record(JobRun.success(JOB, now, now, 0, "done"));
        recorder.recordSkipped(JOB, now, "held elsewhere");
        recorder.latestRuns();

        assertThat(checked).isTrue();
        assertThat(TenantContext.isPlatformScope()).isFalse();
    }

    @Test
    @DisplayName("a failure to read the runs is propagated, so a screen can say they cannot be read")
    void readFailureIsPropagated() {
        JobRunRepository repository = Mockito.mock(JobRunRepository.class);
        when(repository.findAllRuns()).thenThrow(new IllegalStateException("database down"));

        assertThatThrownBy(() -> new JpaJobRunRecorder(repository).latestRuns())
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("the auto-configuration builds a persistent recorder when JPA is available")
    void autoConfigurationBuildsARecorder() {
        String jdbcUrl = "jdbc:h2:mem:jobrun-autoconfig-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        HibernateJpaAutoConfiguration.class,
                        TransactionAutoConfiguration.class,
                        AopAutoConfiguration.class,
                        JobRunAutoConfiguration.class))
                .withUserConfiguration(EntityScanConfig.class)
                .withBean(DataSource.class, () -> newDataSource(jdbcUrl))
                .withPropertyValues(
                        "spring.jpa.hibernate.ddl-auto=create-drop",
                        "spring.jpa.open-in-view=false",
                        "spring.jpa.properties.jakarta.persistence.validation.mode=none",
                        "spring.jpa.properties.hibernate.integration.beanvalidation=false")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    JobRunRecorder recorder = ctx.getBean(JobRunRecorder.class);
                    assertThat(recorder).isInstanceOf(JpaJobRunRecorder.class);
                    assertThat(recorder.isPersistent()).isTrue();

                    Instant now = Instant.now();
                    recorder.record(JobRun.success(JOB, now, now, 1, "corrected 1 counter"));
                    assertThat(recorder.latestRuns()).hasSize(1);
                });
    }

    @Test
    @DisplayName("recording turned off yields the no-op recorder: jobs still run, nothing is kept")
    void autoConfigurationFallsBackWhenRecordingIsOff() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(JobRunAutoConfiguration.class))
                .withPropertyValues("holon.tenant.job-runs.enabled=false")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    JobRunRecorder recorder = ctx.getBean(JobRunRecorder.class);
                    assertThat(recorder.isPersistent()).isFalse();

                    Instant now = Instant.now();
                    recorder.record(JobRun.success(JOB, now, now, 1, "corrected 1 counter"));
                    recorder.recordSkipped(JOB, now, "held elsewhere");
                    assertThat(recorder.latestRuns()).isEmpty();
                });
    }

    // -------------------------------------------------------------------------
    // Support
    // -------------------------------------------------------------------------

    private static JobRunRecorder recorder(ApplicationContext ctx) {
        return new JpaJobRunRecorder(HolonSaasRepositoryFactory.create(JobRunRepository.class,
                ctx.getBean(EntityManagerFactory.class), ctx));
    }

    private static DataSource newDataSource(String jdbcUrl) {
        SimpleDriverDataSource dataSource = new SimpleDriverDataSource();
        dataSource.setDriverClass(org.h2.Driver.class);
        dataSource.setUrl(jdbcUrl);
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        return dataSource;
    }

    private static void runWithJpa(Consumer<ApplicationContext> assertions) {
        String jdbcUrl = "jdbc:h2:mem:jobrun-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        HibernateJpaAutoConfiguration.class,
                        TransactionAutoConfiguration.class,
                        AopAutoConfiguration.class))
                .withUserConfiguration(EntityScanConfig.class)
                .withBean(DataSource.class, () -> newDataSource(jdbcUrl))
                .withPropertyValues(
                        "spring.jpa.hibernate.ddl-auto=create-drop",
                        "spring.jpa.open-in-view=false",
                        "spring.jpa.properties.jakarta.persistence.validation.mode=none",
                        "spring.jpa.properties.hibernate.integration.beanvalidation=false")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertions.accept(ctx);
                });
    }

    @EntityScan("com.holonplatform.multitenant.job")
    static class EntityScanConfig {
    }
}

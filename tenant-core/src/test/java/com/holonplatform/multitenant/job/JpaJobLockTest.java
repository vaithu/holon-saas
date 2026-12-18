package com.holonplatform.multitenant.job;

import com.holonplatform.multitenant.HolonSaasRepositoryFactory;
import com.holonplatform.multitenant.TenantContext;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

/**
 * Tests for {@link JpaJobLock} against a real Hibernate persistence unit on in-memory H2 (no
 * Docker): the primary key as the insert arbiter, the conditional take-over of an expired lease,
 * owner-scoped release and the fail-closed behaviour.
 */
class JpaJobLockTest {

    private static final String JOB = "billing.renewals";

    @Test
    @DisplayName("acquiring an unlocked job inserts a row, releases on close, and can be re-acquired")
    void acquireReleaseReacquire() {
        runWithJpa(ctx -> {
            JpaJobLock lock = jobLock(ctx);

            Optional<JobLock.JobLockHandle> handle = lock.tryAcquire(JOB, Duration.ofSeconds(30));

            assertThat(handle).isPresent();
            assertThat(handle.get().isHeld()).isTrue();

            handle.get().close();
            assertThat(handle.get().isHeld()).isFalse();

            // The row is gone, so the same job can be acquired again straight away.
            assertThat(lock.tryAcquire(JOB, Duration.ofSeconds(30))).isPresent();
        });
    }

    @Test
    @DisplayName("a live lease held by another instance cannot be acquired")
    void liveLeaseIsNotAcquiredTwice() {
        runWithJpa(ctx -> {
            JpaJobLock first = jobLock(ctx);
            JpaJobLock second = jobLock(ctx);

            Optional<JobLock.JobLockHandle> held = first.tryAcquire(JOB, Duration.ofSeconds(30));

            assertThat(held).isPresent();
            assertThat(second.tryAcquire(JOB, Duration.ofSeconds(30))).isEmpty();
        });
    }

    @Test
    @DisplayName("an expired lease is taken over by another instance")
    void expiredLeaseIsTakenOver() {
        runWithJpa(ctx -> {
            JpaJobLock first = jobLock(ctx);
            JpaJobLock second = jobLock(ctx);

            Optional<JobLock.JobLockHandle> expired = first.tryAcquire(JOB, Duration.ofMillis(1));
            assertThat(expired).isPresent();

            // The lease is 1ms; waiting generously makes the expiry deterministic without
            // relying on the two clocks agreeing to the millisecond.
            pause(50);

            Optional<JobLock.JobLockHandle> takenOver = second.tryAcquire(JOB, Duration.ofSeconds(30));
            assertThat(takenOver).isPresent();
            assertThat(takenOver.get().isHeld()).isTrue();

            // The original handle lost ownership: it must report not held and its close() must
            // not delete the new owner's row.
            assertThat(expired.get().isHeld()).isFalse();
            expired.get().close();
            assertThat(takenOver.get().isHeld()).isTrue();
            assertThat(jobLock(ctx).tryAcquire(JOB, Duration.ofSeconds(30))).isEmpty();
        });
    }

    @Test
    @DisplayName("the primary key rejects a second insert of the same lock name")
    void insertIsArbitratedByThePrimaryKey() {
        runWithJpa(ctx -> {
            JobLockRepository repository = repository(ctx);
            Instant now = Instant.now();

            assertThat(repository.insertLock(JOB, "owner-a", now, now.plusSeconds(30))).isEqualTo(1);

            assertThatThrownBy(() -> repository.insertLock(JOB, "owner-b", now, now.plusSeconds(30)))
                    .isInstanceOf(DataIntegrityViolationException.class);
        });
    }

    @Test
    @DisplayName("the take-over update only matches an expired lease")
    void takeoverIsConditionalOnExpiry() {
        runWithJpa(ctx -> {
            JobLockRepository repository = repository(ctx);
            Instant now = Instant.now();

            repository.insertLock(JOB, "owner-a", now, now.plusSeconds(30));
            assertThat(repository.takeOverExpired(JOB, "owner-b", now, now.plusSeconds(60), now))
                    .as("a live lease must not be taken over")
                    .isZero();

            Instant later = now.plusSeconds(31);
            assertThat(repository.takeOverExpired(JOB, "owner-b", later, later.plusSeconds(60), later))
                    .as("the expired lease must be taken over exactly once")
                    .isEqualTo(1);
            assertThat(repository.takeOverExpired(JOB, "owner-c", later, later.plusSeconds(60), later))
                    .as("a second contender loses the race for the same expired lease")
                    .isZero();
        });
    }

    @Test
    @DisplayName("every repository call runs inside platform scope so the lock stays in the platform schema")
    void repositoryCallsRunInPlatformScope() {
        JobLockRepository repository = Mockito.mock(JobLockRepository.class);
        AtomicBoolean checked = new AtomicBoolean(false);

        when(repository.insertLock(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(),
                ArgumentMatchers.any(Instant.class), ArgumentMatchers.any(Instant.class)))
                .thenAnswer(invocation -> {
                    assertThat(TenantContext.isPlatformScope()).isTrue();
                    checked.set(true);
                    return 1;
                });
        when(repository.findLock(JOB)).thenAnswer(invocation -> {
            assertThat(TenantContext.isPlatformScope()).isTrue();
            return Optional.of(new JobLockEntity(JOB, "someone", Instant.now(), Instant.now().plusSeconds(30)));
        });
        when(repository.deleteOwned(ArgumentMatchers.anyString(), ArgumentMatchers.anyString()))
                .thenAnswer(invocation -> {
                    assertThat(TenantContext.isPlatformScope()).isTrue();
                    return 1;
                });

        JpaJobLock lock = new JpaJobLock(repository);
        Optional<JobLock.JobLockHandle> handle = lock.tryAcquire(JOB, Duration.ofSeconds(30));

        assertThat(checked).isTrue();
        assertThat(handle).isPresent();
        handle.get().isHeld();
        handle.get().close();
        assertThat(TenantContext.isPlatformScope()).isFalse();
    }

    @Test
    @DisplayName("an unreachable store fails closed with an empty optional and never throws")
    void unreachableStoreFailsClosed() {
        JobLockRepository repository = Mockito.mock(JobLockRepository.class);
        when(repository.insertLock(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(),
                ArgumentMatchers.any(Instant.class), ArgumentMatchers.any(Instant.class)))
                .thenThrow(new IllegalStateException("database down"));

        JpaJobLock lock = new JpaJobLock(repository);

        assertThat(lock.tryAcquire(JOB, Duration.ofSeconds(30))).isEmpty();
        assertThat(lock.isDistributed()).isTrue();
    }

    @Test
    @DisplayName("a failed take-over also fails closed")
    void failedTakeoverFailsClosed() {
        JobLockRepository repository = Mockito.mock(JobLockRepository.class);
        when(repository.insertLock(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(),
                ArgumentMatchers.any(Instant.class), ArgumentMatchers.any(Instant.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate key"));
        when(repository.takeOverExpired(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(),
                ArgumentMatchers.any(Instant.class), ArgumentMatchers.any(Instant.class),
                ArgumentMatchers.any(Instant.class)))
                .thenThrow(new IllegalStateException("database down"));

        JpaJobLock lock = new JpaJobLock(repository);

        assertThat(lock.tryAcquire(JOB, Duration.ofSeconds(30))).isEmpty();
    }

    @Test
    @DisplayName("isHeld re-reads the owner and expiry and returns false when the read fails")
    void isHeldReReadsOwnerAndExpiry() {
        JobLockRepository repository = Mockito.mock(JobLockRepository.class);
        when(repository.insertLock(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(),
                ArgumentMatchers.any(Instant.class), ArgumentMatchers.any(Instant.class)))
                .thenReturn(1);
        when(repository.findLock(JOB)).thenThrow(new IllegalStateException("database down"));

        JpaJobLock lock = new JpaJobLock(repository);
        Optional<JobLock.JobLockHandle> handle = lock.tryAcquire(JOB, Duration.ofSeconds(30));

        assertThat(handle).isPresent();
        assertThat(handle.get().isHeld()).isFalse();

        // close() must also swallow a failure: the lease expires on its own.
        when(repository.deleteOwned(ArgumentMatchers.anyString(), ArgumentMatchers.anyString()))
                .thenThrow(new IllegalStateException("database down"));
        handle.get().close();
    }

    @Test
    @DisplayName("selecting JDBC builds a (distributed) JpaJobLock bean when JPA is available")
    void autoConfigurationBuildsJpaJobLock() {
        String jdbcUrl = "jdbc:h2:mem:joblock-autoconfig-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        DataSource dataSource = newDataSource(jdbcUrl);

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        HibernateJpaAutoConfiguration.class,
                        TransactionAutoConfiguration.class,
                        AopAutoConfiguration.class,
                        JobLockAutoConfiguration.class))
                .withUserConfiguration(EntityScanConfig.class)
                .withBean(DataSource.class, () -> dataSource)
                .withPropertyValues(
                        "holon.tenant.job-lock.type=JDBC",
                        "spring.jpa.hibernate.ddl-auto=create-drop",
                        "spring.jpa.open-in-view=false",
                        "spring.jpa.properties.jakarta.persistence.validation.mode=none",
                        "spring.jpa.properties.hibernate.integration.beanvalidation=false")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    JobLock jobLock = ctx.getBean(JobLock.class);
                    assertThat(jobLock).isInstanceOf(JpaJobLock.class);
                    assertThat(jobLock.isDistributed()).isTrue();
                    assertThat(jobLock.tryAcquire(JOB, Duration.ofSeconds(30))).isPresent();
                });
    }

    // -------------------------------------------------------------------------
    // Support
    // -------------------------------------------------------------------------

    private static JpaJobLock jobLock(ApplicationContext ctx) {
        return new JpaJobLock(repository(ctx));
    }

    private static JobLockRepository repository(ApplicationContext ctx) {
        return HolonSaasRepositoryFactory.create(JobLockRepository.class,
                ctx.getBean(EntityManagerFactory.class), ctx);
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
        String jdbcUrl = "jdbc:h2:mem:joblock-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
        DataSource dataSource = newDataSource(jdbcUrl);

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        HibernateJpaAutoConfiguration.class,
                        TransactionAutoConfiguration.class,
                        AopAutoConfiguration.class))
                .withUserConfiguration(EntityScanConfig.class)
                .withBean(DataSource.class, () -> dataSource)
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

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for a lock lease to expire", e);
        }
    }

    @EntityScan("com.holonplatform.multitenant.job")
    static class EntityScanConfig {
    }
}

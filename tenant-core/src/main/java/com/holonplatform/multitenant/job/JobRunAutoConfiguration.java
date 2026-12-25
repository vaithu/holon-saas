package com.holonplatform.multitenant.job;

import com.holonplatform.multitenant.HolonSaasRepositoryFactory;
import jakarta.persistence.EntityManagerFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/**
 * Spring Boot auto-configuration for the framework's {@link JobRunRecorder}.
 *
 * <h2>Selection</h2>
 * <p>With a JPA {@code EntityManagerFactory} the recorder persists runs into the platform-schema
 * {@code tenant_job_run} table. Without one - or with {@code holon.tenant.job-runs.enabled=false} -
 * the application gets the no-op recorder: every job still runs, and the console says that nothing
 * is recorded rather than showing an empty screen that means "nothing ran".
 *
 * <p>The repository interface lives in {@code tenant-core}, outside any consuming application's
 * base package, so it is built explicitly through {@link HolonSaasRepositoryFactory} rather than
 * discovered by {@code @EnableJpaRepositories} scanning - the same rule {@link JobLockAutoConfiguration}
 * follows.
 *
 * @since 1.1.0
 */
@AutoConfiguration(after = JobLockAutoConfiguration.class)
public class JobRunAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(JobRunAutoConfiguration.class);

    /** Property turning the recording of job runs off. */
    public static final String ENABLED_PROPERTY = "holon.tenant.job-runs.enabled";

    @Bean
    @ConditionalOnMissingBean(JobRunRecorder.class)
    public JobRunRecorder jobRunRecorder(Environment environment,
                                         ObjectProvider<EntityManagerFactory> entityManagerFactoryProvider,
                                         BeanFactory beanFactory) {
        if (!environment.getProperty(ENABLED_PROPERTY, Boolean.class, true)) {
            log.info("Job runs are not recorded: {} is false", ENABLED_PROPERTY);
            return JobRunRecorder.noop();
        }
        EntityManagerFactory entityManagerFactory = entityManagerFactoryProvider.getIfAvailable();
        if (entityManagerFactory == null) {
            log.warn("No JPA EntityManagerFactory: scheduled jobs will run, but nothing about their runs is "
                    + "recorded. Add the tenant_job_run table to the platform schema and a persistence unit to "
                    + "see when a job last ran.");
            return JobRunRecorder.noop();
        }
        JobRunRepository repository = HolonSaasRepositoryFactory.create(JobRunRepository.class, entityManagerFactory,
                beanFactory);
        log.info("Recording scheduled job runs in the platform-schema {} table", JobRunEntity.TABLE_NAME);
        return new JpaJobRunRecorder(repository);
    }
}

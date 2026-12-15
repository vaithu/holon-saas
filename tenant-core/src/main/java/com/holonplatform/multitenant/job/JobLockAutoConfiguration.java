package com.holonplatform.multitenant.job;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

import javax.sql.DataSource;
import java.util.Locale;

/**
 * Spring Boot auto-configuration for the framework's {@link JobLock}.
 *
 * <h2>Selection</h2>
 * <table>
 *   <caption>holon.tenant.job-lock.type</caption>
 *   <tr><th>Value</th><th>Behaviour</th></tr>
 *   <tr><td>{@code NOOP} (default)</td><td>{@link NoOpJobLock} — single-JVM only; a WARN is
 *       logged because every application instance would otherwise run every scheduled job</td></tr>
 *   <tr><td>{@code JDBC}</td><td>{@link JdbcJobLock} on the application's primary
 *       {@link DataSource}; fails startup when no {@code DataSource} bean exists — silently
 *       falling back to a no-op lock in a multi-instance deployment is exactly the failure this
 *       property exists to avoid</td></tr>
 *   <tr><td>{@code REDIS}</td><td>Handled by {@code tenant-cache-redis}'s auto-configuration,
 *       which runs before this one. If this configuration is reached with {@code REDIS}
 *       selected, no Redis lock store is available and startup fails closed.</td></tr>
 * </table>
 *
 * <p>The Redis implementation registers itself first (when Redis is on the classpath and a
 * {@code StringRedisTemplate} bean exists); this configuration then backs off through
 * {@link ConditionalOnMissingBean}. That mirrors the rate-limiter selection rule: the
 * distributed implementation wins automatically when the deployment has the infrastructure
 * for it.
 *
 * @since 1.1.0
 */
@AutoConfiguration
public class JobLockAutoConfiguration {

	private static final Logger log = LoggerFactory.getLogger(JobLockAutoConfiguration.class);

	/** Property selecting the job-lock implementation. */
	public static final String TYPE_PROPERTY = "holon.tenant.job-lock.type";

	@Bean
	@ConditionalOnMissingBean(JobLock.class)
	public JobLock jobLock(Environment environment, ObjectProvider<DataSource> dataSourceProvider) {
		String configured = environment.getProperty(TYPE_PROPERTY, "NOOP");
		String type = configured.trim().toUpperCase(Locale.ROOT);
		switch (type) {
			case "JDBC": {
				DataSource dataSource = dataSourceProvider.getIfAvailable();
				if (dataSource == null) {
					throw new IllegalStateException(
							"holon.tenant.job-lock.type=JDBC requires a DataSource bean, but none is present. "
									+ "Configure a DataSource or select a supported lock type.");
				}
				log.info("Using JdbcJobLock for cluster-wide scheduled-job exclusion");
				return new JdbcJobLock(dataSource);
			}
			case "REDIS":
				throw new IllegalStateException(
						"holon.tenant.job-lock.type=REDIS was requested but no Redis JobLock was registered. "
								+ "Add tenant-cache-redis with a StringRedisTemplate bean, or change the property.");
			case "NOOP":
				log.warn("Using NoOpJobLock: scheduled jobs are NOT mutually excluded across application "
						+ "instances. Configure holon.tenant.job-lock.type=JDBC (or REDIS with tenant-cache-redis) "
						+ "in a multi-instance deployment.");
				return new NoOpJobLock();
			default:
				throw new IllegalArgumentException("Unsupported holon.tenant.job-lock.type='" + configured
						+ "'. Supported values: NOOP, JDBC, REDIS.");
		}
	}
}

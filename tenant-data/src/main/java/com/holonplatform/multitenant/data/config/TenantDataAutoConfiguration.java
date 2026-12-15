package com.holonplatform.multitenant.data.config;

import com.holonplatform.jdbc.TenantDataSourceProvider;
import com.holonplatform.multitenant.data.SchemaInitSqlProvider;
import com.holonplatform.multitenant.data.SchemaNameResolver;
import com.holonplatform.multitenant.data.TenantDataSourceRegistry;
import com.holonplatform.multitenant.data.datasource.BoundedTenantDataSourceRegistry;
import com.holonplatform.multitenant.data.datasource.SchemaPerTenantDataSourceProvider;
import com.holonplatform.multitenant.data.datasource.TenantAwareDataSource;
import com.holonplatform.multitenant.data.migration.TenantSchemaInitializer;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * Spring Boot auto-configuration for the multi-tenant data layer.
 *
 * <h2>What is auto-configured</h2>
 * <ul>
 *   <li><strong>{@link SchemaNameResolver}</strong> — default prefix/suffix-based resolver</li>
 *   <li><strong>{@link SchemaInitSqlProvider}</strong> — dialect-specific SQL provider</li>
 *   <li><strong>{@link TenantDataSourceProvider}</strong> — built from {@code spring.datasource.*}
 *       properties (via {@code DataSourceProperties}), when {@code spring-boot-jdbc} is on the
 *       classpath. Skipped when the application declares its own bean of this type instead.</li>
 *   <li><strong>{@link TenantDataSourceRegistry}</strong> — bounded LRU pool registry
 *       (registered only when {@link TenantDataSourceProvider} bean is present)</li>
 *   <li><strong>{@link TenantAwareDataSource}</strong> — routing DataSource registered as
 *       {@code @Primary} (can be disabled via {@code holon.tenant.data.primary-data-source=false})</li>
 *   <li><strong>{@link TenantSchemaInitializer}</strong> — Flyway initializer (only when
 *       Flyway is on the classpath and {@link TenantDataSourceRegistry} exists)</li>
 * </ul>
 *
 * <h2>Application responsibilities</h2>
 * <p>None, for the common case: the default {@link TenantDataSourceProvider} above covers
 * SCHEMA_PER_TENANT / DATABASE_PER_TENANT strategies using the application's own
 * {@code spring.datasource.*} connection details. Register a custom
 * {@link TenantDataSourceProvider} bean instead only if per-tenant connections need something
 * the default can't express (e.g. per-tenant credentials from a secrets manager).
 */
@AutoConfiguration
// The metrics section below conditions on a MeterRegistry bean, which Boot's own
// auto-configuration contributes. @ConditionalOnBean is evaluated in auto-configuration order,
// so without this the condition is tested before the registry exists and the pool gauges are
// silently never registered — the metrics look absent rather than broken. Referenced by name
// because the packages moved between Boot 3 and Boot 4; unknown names are simply ignored.
@AutoConfigureAfter(name = {
		"org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration",
		"org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration",
		"org.springframework.boot.micrometer.metrics.autoconfigure.export.simple.SimpleMetricsExportAutoConfiguration",
		"org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration",
		"org.springframework.boot.actuate.autoconfigure.metrics.CompositeMeterRegistryAutoConfiguration",
		"org.springframework.boot.actuate.autoconfigure.metrics.export.simple.SimpleMetricsExportAutoConfiguration"
})
@EnableConfigurationProperties(TenantDataProperties.class)
public class TenantDataAutoConfiguration {

	// -------------------------------------------------------------------------
	// SchemaNameResolver
	// -------------------------------------------------------------------------

	@Bean
	@ConditionalOnMissingBean(SchemaNameResolver.class)
	public SchemaNameResolver schemaNameResolver(TenantDataProperties properties) {
		return SchemaNameResolver.withPrefixAndSuffix(
				properties.getSchemaPrefix(), properties.getSchemaSuffix());
	}

	// -------------------------------------------------------------------------
	// SchemaInitSqlProvider
	// -------------------------------------------------------------------------

	@Bean
	@ConditionalOnMissingBean(SchemaInitSqlProvider.class)
	public SchemaInitSqlProvider schemaInitSqlProvider(TenantDataProperties properties) {
		return SchemaInitSqlProvider.forDialect(properties.getDialect());
	}

	// -------------------------------------------------------------------------
	// TenantDataSourceProvider — default, built from spring.datasource.* properties
	// -------------------------------------------------------------------------

	/**
	 * Builds a default {@link TenantDataSourceProvider} from Spring Boot's own
	 * {@link DataSourceProperties} (the plain POJO bound from {@code spring.datasource.*}) —
	 * deliberately <em>not</em> from a {@code DataSource}/{@code HikariDataSource}-typed bean.
	 * A {@code spring-boot-data-source-decorator} (or similar) library transitively present on
	 * an application's classpath wraps every {@code DataSource} bean in a proxy via a
	 * {@code BeanPostProcessor}, silently making any bean declared as concrete type
	 * {@code HikariDataSource} an incompatible type once injected elsewhere. Reading the
	 * connection details as plain strings and building the Hikari template inline — never
	 * registering it as its own bean — sidesteps that entirely. This is exactly the workaround
	 * a real consuming application had to discover independently before this default existed.
	 *
	 * <p>Skipped when the application already declares its own {@link TenantDataSourceProvider}
	 * bean, or when no {@link DataSourceProperties} bean is present (e.g.
	 * {@code spring-boot-jdbc} isn't on the classpath at all, or Spring Boot's own
	 * {@code DataSourceAutoConfiguration} hasn't run for some reason).
	 */
	@Bean
	@ConditionalOnBean(DataSourceProperties.class)
	@ConditionalOnMissingBean(TenantDataSourceProvider.class)
	public TenantDataSourceProvider tenantDataSourceProvider(
			DataSourceProperties dataSourceProperties,
			SchemaNameResolver schemaNameResolver,
			SchemaInitSqlProvider schemaInitSqlProvider,
			TenantDataProperties tenantDataProperties) {

		HikariDataSource template = new HikariDataSource();
		template.setJdbcUrl(dataSourceProperties.determineUrl());
		template.setUsername(dataSourceProperties.getUsername());
		template.setPassword(dataSourceProperties.getPassword());
		template.setDriverClassName(dataSourceProperties.determineDriverClassName());

		return SchemaPerTenantDataSourceProvider.from(
				template, schemaNameResolver, schemaInitSqlProvider, tenantDataProperties);
	}

	// -------------------------------------------------------------------------
	// TenantDataSourceRegistry  (only when a TenantDataSourceProvider bean exists)
	// -------------------------------------------------------------------------

	@Bean
	@ConditionalOnBean(TenantDataSourceProvider.class)
	@ConditionalOnMissingBean(TenantDataSourceRegistry.class)
	public TenantDataSourceRegistry tenantDataSourceRegistry(TenantDataSourceProvider provider,
			TenantDataProperties properties) {
		return new BoundedTenantDataSourceRegistry(provider, properties.getMaxPools());
	}

	// -------------------------------------------------------------------------
	// TenantAwareDataSource  — primary DataSource
	// -------------------------------------------------------------------------

	/**
	 * Registers the {@link TenantAwareDataSource} as the {@code @Primary} DataSource
	 * for all strategies.
	 *
	 * <p>Skipped when {@code holon.tenant.data.primary-data-source=false} or when
	 * no {@link TenantDataSourceRegistry} is available (i.e. no
	 * {@code com.holonplatform.jdbc.TenantDataSourceProvider} bean is registered).
	 */
	@Bean("tenantAwareDataSource")
	@Primary
	@ConditionalOnBean(TenantDataSourceRegistry.class)
	@ConditionalOnMissingBean(name = "tenantAwareDataSource")
	@ConditionalOnProperty(name = "holon.tenant.data.primary-data-source", havingValue = "true", matchIfMissing = true)
	public TenantAwareDataSource tenantAwareDataSource(
			TenantDataSourceRegistry registry,
			TenantDataProperties properties) {
		TenantAwareDataSource dataSource = new TenantAwareDataSource(properties.getSchemaStrategy(), registry);
		dataSource.setFailOnMissingContext(properties.isFailOnMissingContext());
		// Infrastructure bootstrap (Hibernate dialect detection, platform Flyway migrations) needs
		// the platform connection before any tenant or platform scope exists. The window closes in
		// TenantAwareDataSource.afterSingletonsInstantiated(), i.e. before the context is refreshed,
		// so every request and background thread of the running application still fails closed.
		dataSource.setStartupPhase(true);
		return dataSource;
	}


	// -------------------------------------------------------------------------
	// TenantSchemaInitializer  — only when Flyway is on the classpath
	// -------------------------------------------------------------------------

	@Bean
	@ConditionalOnClass(Flyway.class)
	@ConditionalOnBean(TenantDataSourceRegistry.class)
	@ConditionalOnMissingBean(TenantSchemaInitializer.class)
	public TenantSchemaInitializer tenantSchemaInitializer(
			TenantDataSourceRegistry registry,
			SchemaNameResolver schemaNameResolver,
			TenantDataProperties properties,
			ApplicationEventPublisher eventPublisher) {

		TenantSchemaInitializer initializer = new TenantSchemaInitializer(
				registry, schemaNameResolver);
		initializer.setMigrationLocations(properties.getMigrationLocations());
		initializer.setEventPublisher(eventPublisher);
		initializer.setDialect(properties.getDialect());
		initializer.setAutoCreateSchema(properties.isAutoCreateSchema());
		return initializer;
	}

	// -------------------------------------------------------------------------
	// Metrics (optional) — isolated in its own nested @Configuration class, gated by
	// @ConditionalOnClass at the CLASS level, so that io.micrometer.core.instrument.MeterRegistry
	// is never resolved/loaded (and TenantDataAutoConfiguration itself never fails to load) when
	// Micrometer isn't on the application's classpath. Activates automatically as soon as a
	// MeterRegistry bean exists (e.g. via spring-boot-starter-actuator).
	// -------------------------------------------------------------------------

	@Configuration(proxyBeanMethods = false)
	@ConditionalOnClass(MeterRegistry.class)
	static class TenantDataMetricsConfiguration {

		/**
		 * Wires the {@link SchemaPerTenantDataSourceProvider} (when that's the active
		 * {@link TenantDataSourceProvider}) with the application's {@code MeterRegistry} so every
		 * per-tenant HikariCP pool self-reports {@code hikaricp.*} metrics, and registers gauges
		 * tracking how close the cached-pool count is to its configured bound — see
		 * {@link SchemaPerTenantDataSourceProvider}'s and {@link BoundedTenantDataSourceRegistry}'s
		 * class Javadoc for why both matter at 10k-user scale.
		 */
		@Bean
		@ConditionalOnBean(MeterRegistry.class)
		public TenantDataSourceMetricsBinder tenantDataSourceMetricsBinder(
				TenantDataSourceProvider provider,
				ObjectProvider<TenantDataSourceRegistry> registry,
				TenantDataProperties properties,
				MeterRegistry meterRegistry) {

			if (provider instanceof SchemaPerTenantDataSourceProvider schemaPerTenantProvider) {
				schemaPerTenantProvider.setMeterRegistry(meterRegistry);
			}
			registry.ifAvailable(r -> {
				meterRegistry.gauge("holon.tenant.datasource.pools.active", r, TenantDataSourceRegistry::size);
				meterRegistry.gauge("holon.tenant.datasource.pools.max", properties.getMaxPools());
			});
			return new TenantDataSourceMetricsBinder();
		}
	}

	/** No-op marker bean confirming {@link TenantDataMetricsConfiguration} ran; carries no state. */
	static final class TenantDataSourceMetricsBinder {
	}
}






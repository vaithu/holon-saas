package com.holonplatform.multitenant.data.datasource;

import com.holonplatform.multitenant.data.DatabaseDialect;
import com.holonplatform.multitenant.data.SchemaInitSqlProvider;
import com.holonplatform.multitenant.data.config.TenantDataProperties;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link SchemaPerTenantDataSourceProvider}.
 */
@ExtendWith(OutputCaptureExtension.class)
class SchemaPerTenantDataSourceProviderTest {

	@Test
	void masterConnectionPropertiesReadOnlyAndCatalogArePropagatedToTenantPools() {
		HikariDataSource master = mock(HikariDataSource.class);
		when(master.getJdbcUrl()).thenReturn("jdbc:h2:mem:provider-test");
		when(master.getUsername()).thenReturn("app");
		when(master.getPassword()).thenReturn("secret");
		// H2 is the driver on this module's test classpath; the point of the test is that the
		// master's connection properties are propagated, not which driver is named.
		when(master.getDriverClassName()).thenReturn("org.h2.Driver");
		Properties masterProps = new Properties();
		masterProps.setProperty("sslmode", "require");
		masterProps.setProperty("applicationName", "holon-saas");
		when(master.getDataSourceProperties()).thenReturn(masterProps);
		when(master.isReadOnly()).thenReturn(true);
		when(master.getCatalog()).thenReturn("appdb");
		when(master.getSchema()).thenReturn("public");
		when(master.getTransactionIsolation()).thenReturn("TRANSACTION_READ_COMMITTED");

		AtomicReference<HikariConfig> captured = new AtomicReference<>();
		SchemaPerTenantDataSourceProvider provider = new SchemaPerTenantDataSourceProvider(
				master,
				id -> "tenant_" + id,
				SchemaInitSqlProvider.forDialect(DatabaseDialect.POSTGRESQL)) {
			@Override
			protected HikariDataSource createPool(HikariConfig config) {
				captured.set(config);
				return mock(HikariDataSource.class);
			}
		};

		provider.getDataSource("acme");

		HikariConfig config = captured.get();
		assertThat(config).isNotNull();
		assertThat(config.getDataSourceProperties())
				.containsEntry("sslmode", "require")
				.containsEntry("applicationName", "holon-saas");
		assertThat(config.getDataSourceProperties()).isNotSameAs(masterProps);
		assertThat(config.isReadOnly()).isTrue();
		assertThat(config.getCatalog()).isEqualTo("appdb");
		assertThat(config.getSchema()).isEqualTo("public");
		assertThat(config.getTransactionIsolation()).isEqualTo("TRANSACTION_READ_COMMITTED");
		assertThat(config.getPoolName()).isEqualTo("tenant-acme");
		assertThat(config.getConnectionInitSql()).isEqualTo("SET search_path TO \"tenant_acme\"");
	}

	@Test
	void from_warnsAtStartup_whenPoolBudgetIsExceeded(CapturedOutput output) {
		TenantDataProperties properties = new TenantDataProperties();
		properties.setMaxPools(100);
		properties.setPoolMaxSize(20);
		properties.setMaxTotalConnections(500);

		SchemaPerTenantDataSourceProvider.from(
				mock(HikariDataSource.class),
				id -> "tenant_" + id,
				SchemaInitSqlProvider.forDialect(DatabaseDialect.POSTGRESQL),
				properties);

		assertThat(output.getOut())
				.contains("connection budget exceeded")
				.contains("2000")
				.contains("500");
	}

	@Test
	void from_doesNotWarn_whenPoolBudgetIsWithinLimit(CapturedOutput output) {
		TenantDataProperties properties = new TenantDataProperties();
		properties.setMaxPools(20);
		properties.setPoolMaxSize(5);
		properties.setMaxTotalConnections(500);

		SchemaPerTenantDataSourceProvider.from(
				mock(HikariDataSource.class),
				id -> "tenant_" + id,
				SchemaInitSqlProvider.forDialect(DatabaseDialect.POSTGRESQL),
				properties);

		assertThat(output.getOut()).doesNotContain("connection budget exceeded");
	}
}

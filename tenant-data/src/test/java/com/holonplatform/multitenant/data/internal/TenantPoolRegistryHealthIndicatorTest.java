package com.holonplatform.multitenant.data.internal;

import com.holonplatform.multitenant.data.TenantDataSourceRegistry;
import com.holonplatform.multitenant.data.datasource.BoundedTenantDataSourceRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Tests for {@link TenantPoolRegistryHealthIndicator}.
 */
class TenantPoolRegistryHealthIndicatorTest {

	@Test
	void reportsUp_whenThePlatformPoolValidates() throws Exception {
		Connection connection = mock(Connection.class);
		when(connection.isValid(anyInt())).thenReturn(true);
		DataSource platform = mock(DataSource.class);
		when(platform.getConnection()).thenReturn(connection);

		BoundedTenantDataSourceRegistry registry =
				new BoundedTenantDataSourceRegistry(id -> platform, 5, 2, 10L);
		registry.getDataSource(null);

		Health health = new TenantPoolRegistryHealthIndicator(registry).health();

		assertThat(health.getStatus()).isEqualTo(Status.UP);
		assertThat(health.getDetails())
				.containsEntry("platformPool", "reachable")
				.containsEntry("cachedPools", 1)
				.containsEntry("openPools", 1)
				.containsEntry("budgetEnforced", true)
				.containsEntry("budgetPools", 5L);
	}

	@Test
	void reportsDown_whenThePlatformConnectionDoesNotValidate() throws Exception {
		Connection connection = mock(Connection.class);
		when(connection.isValid(anyInt())).thenReturn(false);
		DataSource platform = mock(DataSource.class);
		when(platform.getConnection()).thenReturn(connection);

		BoundedTenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(id -> platform, 5);
		registry.getDataSource(null);

		Health health = new TenantPoolRegistryHealthIndicator(registry).health();

		assertThat(health.getStatus()).isEqualTo(Status.DOWN);
		assertThat(health.getDetails()).containsEntry("platformPool", "connection did not validate");
	}

	@Test
	void reportsDown_whenThePlatformPoolCannotHandOutAConnection() throws Exception {
		DataSource platform = mock(DataSource.class);
		when(platform.getConnection()).thenThrow(new SQLException("pool exhausted"));

		BoundedTenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(id -> platform, 5);
		registry.getDataSource(null);

		Health health = new TenantPoolRegistryHealthIndicator(registry).health();

		assertThat(health.getStatus()).isEqualTo(Status.DOWN);
		assertThat(health.getDetails()).containsEntry("platformPool", "unreachable");
		assertThat(health.getDetails().get("error").toString()).contains("pool exhausted");
	}

	@Test
	void reportsUp_withoutOpeningAnything_whenNoPlatformPoolExistsYet() {
		AtomicInteger created = new AtomicInteger();
		BoundedTenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(id -> {
			created.incrementAndGet();
			return mock(DataSource.class);
		}, 5);

		Health health = new TenantPoolRegistryHealthIndicator(registry).health();

		assertThat(health.getStatus()).isEqualTo(Status.UP);
		assertThat(health.getDetails()).containsEntry("platformPool", "not created yet");
		// Being polled must never open a pool as a side effect.
		assertThat(created.get()).isZero();
	}

	@Test
	void reportsDown_whenTheRegistryCannotReportItsStatus() {
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		when(registry.status()).thenThrow(new IllegalStateException("boom"));

		Health health = new TenantPoolRegistryHealthIndicator(registry).health();

		assertThat(health.getStatus()).isEqualTo(Status.DOWN);
		assertThat(health.getDetails().get("error").toString()).contains("boom");
	}

	@Test
	void reportsUp_whenTheRegistryDoesNotReportAStatus() {
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);
		when(registry.peekDataSource(null)).thenReturn(Optional.empty());

		Health health = new TenantPoolRegistryHealthIndicator(registry).health();

		assertThat(health.getStatus()).isEqualTo(Status.UP);
		assertThat(health.getDetails()).containsEntry("platformPool", "not created yet");
	}
}

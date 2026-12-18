package com.holonplatform.multitenant.data.datasource;

import com.holonplatform.multitenant.data.TenantConnectionBudgetExceededException;
import com.holonplatform.multitenant.data.TenantDataSourceCreationException;
import com.holonplatform.multitenant.data.TenantPoolRegistryStatus;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Tests for the global connection budget enforced by {@link BoundedTenantDataSourceRegistry}.
 *
 * <p>The budget counts pools that are still <em>open</em>, not pools that are cached: a pool
 * evicted while a connection is checked out keeps its connections against the database until that
 * connection is returned, so a cache-size bound alone does not bound what the database sees.
 */
class BoundedTenantDataSourceRegistryConnectionBudgetTest {

	interface CloseableDataSource extends DataSource, AutoCloseable {
		@Override
		void close();
	}

	/**
	 * A closeable DataSource stub. It does not declare {@code SQLException} because it is used
	 * inside provider lambdas, whose functional interface does not allow checked exceptions.
	 */
	private static CloseableDataSource closeableMock() {
		CloseableDataSource ds = mock(CloseableDataSource.class);
		try {
			when(ds.getConnection()).thenReturn(mock(Connection.class));
		} catch (SQLException e) {
			throw new IllegalStateException(e);
		}
		return ds;
	}

	@Test
	void budget_refusesANewPool_whenEveryOpenPoolIsStillLeased() throws Exception {
		BoundedTenantDataSourceRegistry registry =
				new BoundedTenantDataSourceRegistry(id -> closeableMock(), 10, 2, 4L); // 2 pools

		Connection a = registry.getDataSource("a").getConnection();
		Connection b = registry.getDataSource("b").getConnection();

		assertThatThrownBy(() -> registry.getDataSource("c"))
				.isInstanceOf(TenantConnectionBudgetExceededException.class)
				.isInstanceOf(TenantDataSourceCreationException.class)
				.hasMessageContaining("connection budget")
				.hasMessageContaining("holon.tenant.data.max-total-connections");

		// Refused, not silently opened past the budget.
		assertThat(registry.status().budgetRejections()).isEqualTo(1);
		assertThat(registry.status().openPools()).isEqualTo(2);

		// The refused attempt must not leak: both evicted pools close once their last
		// connection is returned.
		a.close();
		b.close();
		assertThat(registry.status().openPools()).isZero();
	}

	@Test
	void budget_evictsAnIdlePoolToMakeRoom_insteadOfRefusing() throws Exception {
		BoundedTenantDataSourceRegistry registry =
				new BoundedTenantDataSourceRegistry(id -> closeableMock(), 10, 2, 4L); // 2 pools

		registry.getDataSource("a");
		registry.getDataSource("b");
		DataSource c = registry.getDataSource("c");

		assertThat(c).isNotNull();
		assertThat(registry.activeTenantIds()).containsExactlyInAnyOrder("b", "c");
		assertThat(registry.status().openPools()).isEqualTo(2);
		assertThat(registry.status().budgetRejections()).isZero();
		assertThat(registry.status().evictions()).isEqualTo(1);
	}

	@Test
	void budget_neverExceedsTheAllowedNumberOfPools_underChurn() throws Exception {
		AtomicInteger maxOpen = new AtomicInteger();
		BoundedTenantDataSourceRegistry registry =
				new BoundedTenantDataSourceRegistry(id -> closeableMock(), 50, 5, 10L); // 2 pools

		for (int i = 0; i < 30; i++) {
			registry.getDataSource("tenant-" + i);
			maxOpen.accumulateAndGet(registry.status().openPools(), Math::max);
		}

		assertThat(maxOpen.get()).isLessThanOrEqualTo(2);
		assertThat(registry.status().budgetRejections()).isZero();
		assertThat(registry.status().evictions()).isPositive();
	}

	@Test
	void budget_isNotEnforced_whenMaxTotalConnectionsIsNotPositive() throws Exception {
		BoundedTenantDataSourceRegistry registry =
				new BoundedTenantDataSourceRegistry(id -> closeableMock(), 10, 5, 0L);

		for (int i = 0; i < 10; i++) {
			registry.getDataSource("t" + i);
		}

		assertThat(registry.status().budgetEnforced()).isFalse();
		assertThat(registry.status().budgetRejections()).isZero();
		assertThat(registry.status().openPools()).isEqualTo(10);
	}

	@Test
	void budget_refusesEveryPool_whenOnePoolWouldExceedTheWholeBudget() throws Exception {
		BoundedTenantDataSourceRegistry registry =
				new BoundedTenantDataSourceRegistry(id -> closeableMock(), 10, 20, 10L);

		assertThatThrownBy(() -> registry.getDataSource("a"))
				.isInstanceOf(TenantConnectionBudgetExceededException.class)
				.hasMessageContaining("pool-max-size");
	}

	@Test
	void aPoolThatCannotBeClosed_keepsItsBudgetSlot() throws Exception {
		CloseableDataSource stubborn = closeableMock();
		doThrow(new IllegalStateException("cannot close")).when(stubborn).close();

		BoundedTenantDataSourceRegistry registry =
				new BoundedTenantDataSourceRegistry(id -> stubborn, 1, 1, 1L); // 1 pool

		registry.getDataSource("a");
		registry.getDataSource("b"); // evicts "a", whose close fails

		// "a" refused to close, so its connections are still open against the database: the
		// slot must not be counted as freed.
		assertThat(registry.status().openPools()).isEqualTo(2);
	}

	@Test
	void status_reportsBoundsAndCounters() throws Exception {
		BoundedTenantDataSourceRegistry registry =
				new BoundedTenantDataSourceRegistry(id -> closeableMock(), 3, 5, 15L);

		assertThat(registry.status())
				.isEqualTo(new TenantPoolRegistryStatus(0, 0, 3, 5, 15L, 0L, 0L));
		assertThat(registry.status().budgetPools()).isEqualTo(3L);

		registry.getDataSource("a");

		assertThat(registry.status().cachedPools()).isEqualTo(1);
		assertThat(registry.status().openPools()).isEqualTo(1);
	}

	@Test
	void peekDataSource_neverCreatesAPool() throws Exception {
		AtomicInteger providerCalls = new AtomicInteger();
		BoundedTenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(id -> {
			providerCalls.incrementAndGet();
			return closeableMock();
		}, 10);

		assertThat(registry.peekDataSource("acme")).isEmpty();
		assertThat(registry.peekDataSource(null)).isEmpty();
		assertThat(providerCalls.get()).isZero();

		registry.getDataSource("acme");

		assertThat(registry.peekDataSource("acme")).isPresent();
		assertThat(providerCalls.get()).isEqualTo(1);

		registry.evict("acme");

		assertThat(registry.peekDataSource("acme")).isEmpty();
	}
}

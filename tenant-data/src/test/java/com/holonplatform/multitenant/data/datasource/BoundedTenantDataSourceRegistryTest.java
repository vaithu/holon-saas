package com.holonplatform.multitenant.data.datasource;

import com.holonplatform.jdbc.TenantDataSourceProvider;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link BoundedTenantDataSourceRegistry}.
 */
class BoundedTenantDataSourceRegistryTest {

	private static DataSource mockDs(String id) {
		// Use a simple non-closeable stub
		return new SingleConnectionDataSource("jdbc:h2:mem:" + id + ";DB_CLOSE_DELAY=-1", "sa", "", false);
	}

	// -------------------------------------------------------------------------
	// Positive cases
	// -------------------------------------------------------------------------

	@Test
	void getDataSource_createsOnFirstAccess() {
		AtomicInteger callCount = new AtomicInteger();
		TenantDataSourceProvider provider = id -> {
			callCount.incrementAndGet();
			return mockDs(id);
		};
		BoundedTenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(provider, 10);

		DataSource ds1 = registry.getDataSource("acme");
		DataSource ds2 = registry.getDataSource("acme"); // second call → same instance

		assertThat(ds1).isSameAs(ds2);
		assertThat(callCount.get()).isEqualTo(1); // provider called once
	}

	@Test
	void getDataSource_differentTenants_returnsDifferentInstances() {
		BoundedTenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(
				id -> mockDs(id), 10);

		DataSource acme  = registry.getDataSource("acme");
		DataSource beta  = registry.getDataSource("beta");

		assertThat(acme).isNotSameAs(beta);
	}

	@Test
	void size_tracksRegisteredDataSources() {
		BoundedTenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(id -> mockDs(id), 10);

		registry.getDataSource("a");
		registry.getDataSource("b");
		registry.getDataSource("c");

		assertThat(registry.size()).isEqualTo(3);
	}

	@Test
	void activeTenantIds_returnsSnapshot() {
		BoundedTenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(id -> mockDs(id), 10);

		registry.getDataSource("alpha");
		registry.getDataSource("beta");

		assertThat(registry.activeTenantIds()).containsExactlyInAnyOrder("alpha", "beta");
	}

	@Test
	void evict_removesFromCache() {
		BoundedTenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(id -> mockDs(id), 10);

		registry.getDataSource("acme");
		registry.evict("acme");

		assertThat(registry.size()).isZero();
	}

	@Test
	void evict_isNoopForNonExistentTenant() {
		BoundedTenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(id -> mockDs(id), 10);

		assertThatCode(() -> registry.evict("nonexistent")).doesNotThrowAnyException();
	}

	// -------------------------------------------------------------------------
	// Least-recently-used eviction
	//
	// The pool worth keeping is the one still receiving traffic, so eviction is
	// driven by last use rather than by creation order. Re-accessing a tenant
	// protects it; going untouched the longest is what gets a pool evicted.
	// -------------------------------------------------------------------------

	@Test
	void lruEviction_evictsLeastRecentlyUsed_whenCapacityExceeded() {
		BoundedTenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(id -> mockDs(id), 3);

		registry.getDataSource("a");
		registry.getDataSource("b");
		registry.getDataSource("c");
		// Nothing has been re-accessed, so "a" is both the oldest created and the least
		// recently used — adding "d" evicts it.
		registry.getDataSource("d");

		assertThat(registry.size()).isEqualTo(3);
		assertThat(registry.activeTenantIds()).containsExactlyInAnyOrder("b", "c", "d");
	}

	@Test
	void lruEviction_reAccessProtectsAPoolFromEviction() {
		// The case that matters in production: the earliest-created tenant is usually the
		// busiest. Under creation-order eviction it would be evicted and immediately
		// re-created on the next request, thrashing its pool precisely at capacity.
		BoundedTenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(id -> mockDs(id), 3);

		registry.getDataSource("a"); // created first...
		registry.getDataSource("b");
		registry.getDataSource("c");
		registry.getDataSource("a"); // ...but still in active use

		registry.getDataSource("d");

		// "b" has now gone longest without use, so it is the victim — not "a".
		assertThat(registry.activeTenantIds()).containsExactlyInAnyOrder("a", "c", "d");
	}

	@Test
	void lruEviction_survivesRepeatedPressureOnAHotTenant() {
		AtomicInteger creations = new AtomicInteger();
		BoundedTenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(id -> {
			creations.incrementAndGet();
			return mockDs(id);
		}, 3);

		registry.getDataSource("hot");
		// A stream of one-shot tenants keeps the cache permanently at capacity.
		for (int i = 0; i < 20; i++) {
			registry.getDataSource("hot");        // keep it the most recently used
			registry.getDataSource("cold-" + i);
		}

		// The hot tenant's pool must have been created exactly once, never evicted.
		assertThat(registry.activeTenantIds()).contains("hot");
		assertThat(creations.get()).isEqualTo(21); // "hot" + 20 cold tenants
	}

	// -------------------------------------------------------------------------
	// Concurrency
	// -------------------------------------------------------------------------

	@Test
	void concurrentAccess_samesTenant_createsProviderOnlyOnce() throws InterruptedException {
		AtomicInteger creationCount = new AtomicInteger();
		TenantDataSourceProvider provider = id -> {
			creationCount.incrementAndGet();
			return mockDs(id + creationCount.get());
		};
		BoundedTenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(provider, 10);

		int threads = 20;
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch done  = new CountDownLatch(threads);
		ExecutorService exec = Executors.newFixedThreadPool(threads);

		for (int i = 0; i < threads; i++) {
			exec.submit(() -> {
				try {
					start.await();
					registry.getDataSource("shared-tenant");
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				} finally {
					done.countDown();
				}
			});
		}

		start.countDown();
		assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
		exec.shutdown();

		// Provider must be called exactly once for the same tenant
		assertThat(creationCount.get()).isEqualTo(1);
	}

	// -------------------------------------------------------------------------
	// Safe eviction / lease tracking
	// -------------------------------------------------------------------------

	interface CloseableDataSource extends DataSource, AutoCloseable {
		@Override
		void close();
	}

	private static CloseableDataSource closeableMock() throws SQLException {
		CloseableDataSource ds = mock(CloseableDataSource.class);
		when(ds.getConnection()).thenReturn(mock(Connection.class));
		return ds;
	}

	@Test
	void lruEviction_defersCloseUntilInFlightConnectionIsReleased() throws Exception {
		CloseableDataSource a = closeableMock();
		CloseableDataSource b = closeableMock();
		CloseableDataSource c = closeableMock();
		Map<String, DataSource> pools = Map.of("a", a, "b", b, "c", c);
		BoundedTenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(pools::get, 2);

		DataSource viewA = registry.getDataSource("a");
		Connection inFlight = viewA.getConnection();

		registry.getDataSource("b");
		registry.getDataSource("c"); // evicts "a" while its connection is in use

		verify(a, never()).close();
		assertThat(registry.activeTenantIds()).doesNotContain("a");

		inFlight.close();
		verify(a).close();
	}

	@Test
	void explicitEvict_defersCloseUntilInFlightConnectionIsReleased() throws Exception {
		CloseableDataSource a = closeableMock();
		BoundedTenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(id -> a, 10);

		DataSource viewA = registry.getDataSource("a");
		Connection inFlight = viewA.getConnection();

		registry.evict("a");
		verify(a, never()).close();

		inFlight.close();
		verify(a).close();
	}

	@Test
	void evict_takesCreateLock_soItCannotLoseRaceWithPoolCreation() throws Exception {
		CloseableDataSource created = closeableMock();
		CountDownLatch providerStarted = new CountDownLatch(1);
		CountDownLatch allowCreate = new CountDownLatch(1);
		TenantDataSourceProvider provider = id -> {
			try {
				providerStarted.countDown();
				allowCreate.await(5, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			return created;
		};
		BoundedTenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(provider, 10);

		Thread creator = new Thread(() -> registry.getDataSource("a"));
		creator.start();
		assertThat(providerStarted.await(5, TimeUnit.SECONDS)).isTrue();

		Thread evictor = new Thread(() -> registry.evict("a"));
		evictor.start();
		// Evict must wait for the in-progress creation to finish instead of no-op'ing
		// against an empty cache and leaving the newly created pool behind.
		evictor.join(150);
		assertThat(evictor.isAlive()).isTrue();

		allowCreate.countDown();
		creator.join(5000);
		evictor.join(5000);

		assertThat(registry.size()).isZero();
		verify(created).close();
	}

	@Test
	void close_closesPoolsOutsideCreateLock_soCreationIsNotStalled() throws Exception {
		CountDownLatch closeStarted = new CountDownLatch(1);
		CountDownLatch releaseClose = new CountDownLatch(1);
		CloseableDataSource slow = closeableMock();
		doAnswer(invocation -> {
			closeStarted.countDown();
			releaseClose.await(5, TimeUnit.SECONDS);
			return null;
		}).when(slow).close();

		CloseableDataSource other = closeableMock();
		TenantDataSourceProvider provider = id -> "a".equals(id) ? slow : other;
		BoundedTenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(provider, 10);
		registry.getDataSource("a");

		Thread closer = new Thread(registry::close);
		closer.start();
		assertThat(closeStarted.await(5, TimeUnit.SECONDS)).isTrue();

		ExecutorService exec = Executors.newSingleThreadExecutor();
		try {
			Future<DataSource> creation = exec.submit(() -> registry.getDataSource("b"));
			// Must complete while close() is still blocked inside slow.close().
			assertThat(creation.get(2, TimeUnit.SECONDS)).isNotNull();
		} finally {
			releaseClose.countDown();
			closer.join(5000);
			exec.shutdownNow();
		}
		registry.close();
	}

	@Test
	void concurrentEvictionAndCheckout_neverHandsOutAClosedPool() throws Exception {
		AtomicInteger seq = new AtomicInteger();
		TenantDataSourceProvider provider = id -> new TrackingCloseableDataSource();

		BoundedTenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(provider, 3);
		ConcurrentLinkedQueue<Throwable> failures = new ConcurrentLinkedQueue<>();
		int workers = 6;
		CountDownLatch start = new CountDownLatch(1);
		CountDownLatch done = new CountDownLatch(workers + 1);
		ExecutorService exec = Executors.newFixedThreadPool(workers + 1);

		for (int w = 0; w < workers; w++) {
			final int worker = w;
			exec.submit(() -> {
				try {
					start.await();
					List<String> tenants = List.of("a", "b", "c", "d", "e");
					for (int i = 0; i < 300; i++) {
						String tenant = tenants.get((worker + i) % tenants.size());
						DataSource ds = registry.getDataSource(tenant);
						try (Connection c = ds.getConnection()) {
							// lease acquired — pool must stay open until this returns
						}
					}
				} catch (Throwable t) {
					failures.add(t);
				} finally {
					done.countDown();
				}
			});
		}
		// Churn one-shot tenants so the bounded cache constantly evicts pools.
		exec.submit(() -> {
			try {
				start.await();
				for (int i = 0; i < 500; i++) {
					registry.getDataSource("cold-" + seq.incrementAndGet());
				}
			} catch (Throwable t) {
				failures.add(t);
			} finally {
				done.countDown();
			}
		});

		start.countDown();
		assertThat(done.await(20, TimeUnit.SECONDS)).isTrue();
		exec.shutdownNow();

		assertThat(failures).isEmpty();
		registry.close();
	}

	/** Minimal DataSource whose getConnection fails once close() has run. */
	static final class TrackingCloseableDataSource implements CloseableDataSource {
		private final AtomicBoolean closed = new AtomicBoolean();
		private final Connection connection = mock(Connection.class);

		@Override
		public Connection getConnection() throws SQLException {
			if (closed.get()) {
				throw new SQLException("pool closed");
			}
			return connection;
		}

		@Override
		public Connection getConnection(String username, String password) throws SQLException {
			return getConnection();
		}

		@Override
		public void close() {
			closed.set(true);
		}

		@Override
		public PrintWriter getLogWriter() { return null; }

		@Override
		public void setLogWriter(PrintWriter out) { }

		@Override
		public void setLoginTimeout(int seconds) { }

		@Override
		public int getLoginTimeout() { return 0; }

		@Override
		public java.util.logging.Logger getParentLogger() throws SQLFeatureNotSupportedException {
			throw new SQLFeatureNotSupportedException();
		}

		@Override
		public <T> T unwrap(Class<T> iface) throws SQLException {
			throw new SQLException("not a wrapper");
		}

		@Override
		public boolean isWrapperFor(Class<?> iface) { return false; }
	}

	// -------------------------------------------------------------------------
	// Negative cases
	// -------------------------------------------------------------------------

	@Test
	void constructor_throwsOnNullProvider() {
		assertThatThrownBy(() -> new BoundedTenantDataSourceRegistry(null))
				.isInstanceOf(NullPointerException.class);
	}

	@Test
	void constructor_throwsOnZeroMaxSize() {
		assertThatThrownBy(() -> new BoundedTenantDataSourceRegistry(id -> mockDs(id), 0))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void getDataSource_nullTenantId_returnsBootstrapConnection() {
		AtomicInteger callCount = new AtomicInteger();
		TenantDataSourceProvider provider = id -> {
			callCount.incrementAndGet();
			return mockDs(id == null ? "bootstrap" : id);
		};
		BoundedTenantDataSourceRegistry registry = new BoundedTenantDataSourceRegistry(provider);

		DataSource boot1 = registry.getDataSource(null);
		DataSource boot2 = registry.getDataSource(null); // second call → same cached instance
		DataSource tenant = registry.getDataSource("acme");

		assertThat(boot1).isSameAs(boot2);
		assertThat(boot1).isNotSameAs(tenant);
		assertThat(callCount.get()).isEqualTo(2); // once for bootstrap, once for "acme"
		// The bootstrap connection is never surfaced as an active tenant id
		assertThat(registry.activeTenantIds()).containsExactly("acme");
	}
}


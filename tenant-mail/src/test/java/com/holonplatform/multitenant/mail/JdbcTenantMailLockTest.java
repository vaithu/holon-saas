package com.holonplatform.multitenant.mail;

import com.holonplatform.multitenant.mail.internal.JdbcTenantMailLock;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Behaviour of the lease table. These run against a real H2 database rather than a mocked
 * {@code JdbcTemplate}, because the guarantee being tested is a database one: the primary key is
 * what resolves two nodes racing to lock the same tenant, and mocking it away would test nothing.
 */
class JdbcTenantMailLockTest {

    private static final Duration LEASE = Duration.ofMinutes(15);

    private DataSource dataSource;
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void createSchema() {
        // A real pooled-style data source, not a single shared connection: the guarantee under
        // test is that the database resolves concurrent acquisitions, and sharing one connection
        // would serialise the threads and quietly make the race test prove nothing.
        final JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:lock-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");
        this.dataSource = ds;
        this.jdbcTemplate = new JdbcTemplate(ds);
        jdbcTemplate.execute("""
                CREATE TABLE tenant_mail_lock (
                    tenant_id   VARCHAR(128) NOT NULL,
                    owner       VARCHAR(200) NOT NULL,
                    acquired_at TIMESTAMP    NOT NULL,
                    expires_at  TIMESTAMP    NOT NULL,
                    CONSTRAINT pk_tenant_mail_lock PRIMARY KEY (tenant_id)
                )""");
    }

    @AfterEach
    void dropSchema() {
        jdbcTemplate.execute("DROP ALL OBJECTS");
    }

    private TenantMailLock lock(String owner) {
        return new JdbcTenantMailLock(jdbcTemplate, "tenant_mail_lock", owner, Clock.systemUTC());
    }

    private TenantMailLock lock(String owner, Clock clock) {
        return new JdbcTenantMailLock(jdbcTemplate, "tenant_mail_lock", owner, clock);
    }

    private long rowCount() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM tenant_mail_lock", Long.class);
    }

    @Test
    @DisplayName("the first node to ask gets the lease and the second is refused")
    void onlyOneNodeHoldsTheLease() {
        final Optional<TenantMailLock.Lease> first = lock("node-a").tryAcquire("acme", LEASE);
        final Optional<TenantMailLock.Lease> second = lock("node-b").tryAcquire("acme", LEASE);

        assertTrue(first.isPresent());
        assertTrue(second.isEmpty(), "the mailbox is already being polled by node-a");
        assertEquals(1, rowCount());
    }

    @Test
    @DisplayName("releasing a lease lets another node take the mailbox")
    void releaseHandsOverTheMailbox() {
        final TenantMailLock.Lease held = lock("node-a").tryAcquire("acme", LEASE).orElseThrow();
        held.close();

        assertEquals(0, rowCount(), "a released lease leaves no row behind");
        assertTrue(lock("node-b").tryAcquire("acme", LEASE).isPresent());
    }

    @Test
    @DisplayName("different tenants do not block each other")
    void leasesAreScopedToOneTenant() {
        assertTrue(lock("node-a").tryAcquire("acme", LEASE).isPresent());
        assertTrue(lock("node-a").tryAcquire("globex", LEASE).isPresent());
        assertEquals(2, rowCount());
    }

    @Test
    @DisplayName("an expired lease is taken over, so a crashed node cannot stall a mailbox forever")
    void expiredLeaseIsTakenOver() {
        final Instant start = Instant.parse("2026-01-01T10:00:00Z");
        // node-a acquires and then "crashes" — it never releases.
        lock("node-a", Clock.fixed(start, ZoneOffset.UTC)).tryAcquire("acme", Duration.ofMinutes(15));

        // Still inside the lease: nobody may take over.
        final Clock duringLease = Clock.fixed(start.plus(Duration.ofMinutes(5)), ZoneOffset.UTC);
        assertTrue(lock("node-b", duringLease).tryAcquire("acme", LEASE).isEmpty());

        // Past the lease: node-b takes over.
        final Clock afterLease = Clock.fixed(start.plus(Duration.ofMinutes(16)), ZoneOffset.UTC);
        assertTrue(lock("node-b", afterLease).tryAcquire("acme", LEASE).isPresent());

        assertEquals("node-b", jdbcTemplate.queryForObject(
                "SELECT owner FROM tenant_mail_lock WHERE tenant_id = 'acme'", String.class));
        assertEquals(1, rowCount(), "taking over updates the row rather than adding one");
    }

    @Test
    @DisplayName("a node whose lease expired cannot delete the lease that replaced it")
    void releaseDoesNotStealAnotherOwnersLease() {
        final Instant start = Instant.parse("2026-01-01T10:00:00Z");
        final TenantMailLock.Lease stale = lock("node-a", Clock.fixed(start, ZoneOffset.UTC))
                .tryAcquire("acme", Duration.ofMinutes(15)).orElseThrow();

        final Clock afterLease = Clock.fixed(start.plus(Duration.ofMinutes(16)), ZoneOffset.UTC);
        lock("node-b", afterLease).tryAcquire("acme", LEASE).orElseThrow();

        // node-a finally finishes and releases. It must not remove node-b's lease.
        stale.close();

        assertEquals(1, rowCount());
        assertEquals("node-b", jdbcTemplate.queryForObject(
                "SELECT owner FROM tenant_mail_lock WHERE tenant_id = 'acme'", String.class));
    }

    @Test
    @DisplayName("closing a lease twice is harmless")
    void closeIsIdempotent() {
        final TenantMailLock.Lease held = lock("node-a").tryAcquire("acme", LEASE).orElseThrow();
        held.close();
        lock("node-b").tryAcquire("acme", LEASE).orElseThrow();

        // The second close must be a no-op rather than deleting whatever is there now.
        held.close();

        assertEquals(1, rowCount());
    }

    @Test
    @DisplayName("concurrent nodes racing for the same mailbox produce exactly one winner")
    void concurrentAcquisitionHasOneWinner() throws Exception {
        final int nodes = 8;
        final ExecutorService pool = Executors.newFixedThreadPool(nodes);
        final CountDownLatch startLine = new CountDownLatch(1);
        final AtomicInteger winners = new AtomicInteger();
        final List<java.util.concurrent.Future<?>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < nodes; i++) {
                final String owner = "node-" + i;
                futures.add(pool.submit(() -> {
                    startLine.await();
                    if (lock(owner).tryAcquire("acme", LEASE).isPresent()) {
                        winners.incrementAndGet();
                    }
                    return null;
                }));
            }
            startLine.countDown();
            for (var f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, winners.get(), "exactly one node may poll a mailbox at a time");
        assertEquals(1, rowCount());
    }

    @Test
    @DisplayName("a non-positive lease duration is rejected")
    void leaseDurationMustBePositive() {
        final TenantMailLock lock = lock("node-a");
        assertThrows(IllegalArgumentException.class, () -> lock.tryAcquire("acme", Duration.ZERO));
        assertThrows(IllegalArgumentException.class,
                () -> lock.tryAcquire("acme", Duration.ofMinutes(-1)));
    }

    @Test
    @DisplayName("a table name that is not an identifier is rejected rather than concatenated")
    void tableNameIsValidated() {
        assertThrows(IllegalArgumentException.class,
                () -> new JdbcTenantMailLock(dataSource, "lock; DROP TABLE tenant_mail_lock", "node-a"));
    }

    @Test
    @DisplayName("generated owner ids distinguish instances on the same host")
    void generatedOwnerIdsAreUnique() {
        final String a = new JdbcTenantMailLock(dataSource, null, null).getOwnerId();
        final String b = new JdbcTenantMailLock(dataSource, null, null).getOwnerId();

        assertNotEquals(a, b);
        assertFalse(a.isBlank());
    }

    @Test
    @DisplayName("the permissive lock grants everything, which is correct on a single node")
    void noneGrantsEverything() {
        final TenantMailLock none = TenantMailLock.none();

        final TenantMailLock.Lease first = none.tryAcquire("acme", LEASE).orElseThrow();
        assertEquals("acme", first.tenantId());
        assertTrue(none.tryAcquire("acme", LEASE).isPresent());
        first.close();
    }
}

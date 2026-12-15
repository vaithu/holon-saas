package com.holonplatform.multitenant.quotas.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.quotas.QuotaUsageCounterStore;
import com.holonplatform.multitenant.quotas.exception.QuotaStoreException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * JDBC {@link QuotaUsageCounterStore} over the {@code tenant_quota_usage} table.
 *
 * <h2>Why raw JDBC</h2>
 * <p>The whole point of this class is that the admission decision is <em>one statement</em>: a
 * conditional {@code UPDATE} that increments only when the limit allows it. That runs on a plain
 * auto-commit connection and needs no transaction, no ORM flush and no row lock held across
 * application code — and it is exactly the same SQL on H2 and PostgreSQL.
 *
 * <h2>Seeding</h2>
 * <p>The first reservation for a (tenant, key) creates the row with the usage reported by the
 * providers. {@code INSERT} is attempted and a unique-constraint violation is swallowed as
 * "somebody else seeded it" — the same idiom {@code JdbcJobLock} uses for its insert-or-take-over
 * acquisition, and portable across both supported databases without relying on vendor-specific
 * {@code ON CONFLICT}/{@code MERGE} syntax.
 *
 * <h2>Tenant routing</h2>
 * <p>Connections are borrowed from the injected {@link DataSource} without a platform scope: the
 * counters live in the tenant's schema and the router must see the caller's tenant. Callers are
 * required to have the tenant bound — the quota service enforces that before it reaches here.
 * {@link #isReachable()} is the one exception: it runs in platform scope because a health probe
 * runs on an actuator thread where no tenant is bound, and probing without a tenant would fail
 * the tenant-aware DataSource's fail-closed check rather than test the database.
 *
 * @since 1.1.0
 */
public class DataSourceQuotaUsageCounterStore implements QuotaUsageCounterStore {

    private static final Logger log = LoggerFactory.getLogger(DataSourceQuotaUsageCounterStore.class);

    /** Table created by {@code V1.6__operations.sql}. */
    public static final String TABLE_NAME = "tenant_quota_usage";

    /** Seconds allowed for a health probe. */
    private static final int PROBE_TIMEOUT_SECONDS = 2;

    private final DataSource dataSource;

    /**
     * Guards the lazy {@code CREATE TABLE IF NOT EXISTS}. The V1.6 migration creates the table,
     * so this is normally a no-op that succeeds on its first attempt; it exists so a deployment
     * that upgraded the jars before running the migration (or a test database) still works
     * instead of failing every reservation with "table not found". Mirrors
     * {@code JdbcJobLock}'s behaviour for {@code job_locks}.
     */
    private final AtomicBoolean tableEnsured = new AtomicBoolean(false);

    public DataSourceQuotaUsageCounterStore(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource must not be null");
    }

    @Override
    public long currentUsage(String tenantId, String quotaKey) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(quotaKey, "quotaKey must not be null");
        String sql = "SELECT used_units FROM " + TABLE_NAME + " WHERE tenant_id = ? AND quota_key = ?";
        try (Connection connection = dataSource.getConnection()) {
            ensureTable(connection);
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                ps.setString(1, tenantId);
                ps.setString(2, quotaKey);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Math.max(0L, rs.getLong(1)) : 0L;
                }
            }
        } catch (SQLException e) {
            throw new QuotaStoreException(tenantId, quotaKey,
                    "Could not read the quota usage counter for key '" + quotaKey + "'", e);
        }
    }

    @Override
    public boolean tryReserve(String tenantId, String quotaKey, long units, long limit, long seedUsage) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(quotaKey, "quotaKey must not be null");
        if (units <= 0) {
            throw new IllegalArgumentException("units must be positive");
        }
        try (Connection connection = dataSource.getConnection()) {
            ensureTable(connection);
            seedIfAbsent(connection, tenantId, quotaKey, seedUsage);
            String sql = limit < 0
                    ? "UPDATE " + TABLE_NAME + " SET used_units = used_units + ?, updated_at = ?"
                            + " WHERE tenant_id = ? AND quota_key = ?"
                    // The guard is the arbiter: the row is updated only when it still fits the
                    // limit, so two instances racing for the last unit produce one update of 1
                    // and one update of 0 — never two admissions.
                    : "UPDATE " + TABLE_NAME + " SET used_units = used_units + ?, updated_at = ?"
                            + " WHERE tenant_id = ? AND quota_key = ? AND used_units + ? <= ?";
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                Timestamp now = Timestamp.from(Instant.now());
                ps.setLong(1, units);
                ps.setTimestamp(2, now);
                ps.setString(3, tenantId);
                ps.setString(4, quotaKey);
                if (limit >= 0) {
                    ps.setLong(5, units);
                    ps.setLong(6, limit);
                }
                return ps.executeUpdate() == 1;
            }
        } catch (SQLException e) {
            throw new QuotaStoreException(tenantId, quotaKey,
                    "Could not reserve " + units + " unit(s) of quota '" + quotaKey + "'", e);
        }
    }

    @Override
    public void release(String tenantId, String quotaKey, long units) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(quotaKey, "quotaKey must not be null");
        if (units <= 0) {
            return;
        }
        String sql = "UPDATE " + TABLE_NAME
                + " SET used_units = CASE WHEN used_units >= ? THEN used_units - ? ELSE 0 END,"
                + " updated_at = ? WHERE tenant_id = ? AND quota_key = ?";
        try (Connection connection = dataSource.getConnection()) {
            ensureTable(connection);
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                ps.setLong(1, units);
                ps.setLong(2, units);
                ps.setTimestamp(3, Timestamp.from(Instant.now()));
                ps.setString(4, tenantId);
                ps.setString(5, quotaKey);
                ps.executeUpdate();
            }
        } catch (SQLException e) {
            // Nothing was charged: the reservation stays counted, which is conservative (a
            // leaked unit denies a later request rather than admitting one too many) and the
            // reconciliation job resets it on its next pass.
            log.error("Could not release {} unit(s) of quota '{}' for tenant '{}' — the counter "
                    + "stays high until reconciliation repairs it", units, quotaKey, tenantId, e);
        }
    }

    @Override
    public void resetUsage(String tenantId, String quotaKey, long actualUsage) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(quotaKey, "quotaKey must not be null");
        long safeUsage = Math.max(0L, actualUsage);
        String update = "UPDATE " + TABLE_NAME + " SET used_units = ?, updated_at = ?"
                + " WHERE tenant_id = ? AND quota_key = ?";
        try (Connection connection = dataSource.getConnection()) {
            ensureTable(connection);
            try (PreparedStatement ps = connection.prepareStatement(update)) {
                ps.setLong(1, safeUsage);
                ps.setTimestamp(2, Timestamp.from(Instant.now()));
                ps.setString(3, tenantId);
                ps.setString(4, quotaKey);
                if (ps.executeUpdate() == 1) {
                    return;
                }
            }
            // No row yet: insert, and if another instance inserted concurrently, retry the update.
            if (!insertRow(connection, tenantId, quotaKey, safeUsage)) {
                try (PreparedStatement ps = connection.prepareStatement(update)) {
                    ps.setLong(1, safeUsage);
                    ps.setTimestamp(2, Timestamp.from(Instant.now()));
                    ps.setString(3, tenantId);
                    ps.setString(4, quotaKey);
                    ps.executeUpdate();
                }
            }
        } catch (SQLException e) {
            throw new QuotaStoreException(tenantId, quotaKey,
                    "Could not reset the quota usage counter for key '" + quotaKey + "'", e);
        }
    }

    @Override
    public boolean isReachable() {
        try {
            Boolean reachable = TenantContext.callInPlatformScope(() -> {
                try (Connection connection = dataSource.getConnection()) {
                    return connection.isValid(PROBE_TIMEOUT_SECONDS)
                            || probeWithSelect(connection);
                } catch (SQLException e) {
                    log.debug("Quota counter store is not reachable: {}", e.getMessage());
                    return Boolean.FALSE;
                }
            });
            return Boolean.TRUE.equals(reachable);
        } catch (RuntimeException e) {
            log.debug("Quota counter store probe failed: {}", e.getMessage());
            return false;
        }
    }

    private static boolean probeWithSelect(Connection connection) {
        // isValid() is driver-dependent (some return false for otherwise healthy connections);
        // a trivial SELECT is the portable fallback.
        try (PreparedStatement ps = connection.prepareStatement("SELECT 1");
             ResultSet rs = ps.executeQuery()) {
            return rs.next();
        } catch (SQLException e) {
            return false;
        }
    }

    private void seedIfAbsent(Connection connection, String tenantId, String quotaKey, long seedUsage)
            throws SQLException {
        insertRow(connection, tenantId, quotaKey, Math.max(0L, seedUsage));
    }

    /**
     * Inserts a counter row.
     *
     * @return {@code true} when inserted, {@code false} when the row already existed (constraint
     *         violation — the row is there, which is all the caller needs)
     */
    private boolean insertRow(Connection connection, String tenantId, String quotaKey, long usedUnits)
            throws SQLException {
        String sql = "INSERT INTO " + TABLE_NAME
                + " (tenant_id, quota_key, used_units, updated_at) VALUES (?, ?, ?, ?)";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, tenantId);
            ps.setString(2, quotaKey);
            ps.setLong(3, usedUnits);
            ps.setTimestamp(4, Timestamp.from(Instant.now()));
            ps.executeUpdate();
            return true;
        } catch (SQLException e) {
            if (isConstraintViolation(e)) {
                return false;
            }
            throw e;
        }
    }

    /**
     * Creates the counter table on first use (see {@link #tableEnsured}). Deliberately issues the
     * same DDL as {@code V1.6__operations.sql}; if the table already exists the statement is a
     * no-op on both H2 and PostgreSQL.
     */
    private void ensureTable(Connection connection) throws SQLException {
        if (tableEnsured.get()) {
            return;
        }
        String ddl = "CREATE TABLE IF NOT EXISTS " + TABLE_NAME + " ("
                + "tenant_id VARCHAR(100) NOT NULL, "
                + "quota_key VARCHAR(100) NOT NULL, "
                + "used_units BIGINT NOT NULL DEFAULT 0, "
                + "updated_at TIMESTAMP, "
                + "CONSTRAINT pk_tenant_quota_usage PRIMARY KEY (tenant_id, quota_key), "
                + "CONSTRAINT ck_tenant_quota_usage_non_negative CHECK (used_units >= 0))";
        try (Statement statement = connection.createStatement()) {
            statement.execute(ddl);
            tableEnsured.set(true);
        } catch (SQLException e) {
            // Retry on the next call rather than caching a failed DDL run (e.g. a concurrent
            // instance creating the table, or a read-only schema without the migration applied).
            tableEnsured.set(false);
            throw e;
        }
    }

    private static boolean isConstraintViolation(SQLException e) {
        String state = e.getSQLState();
        // SQL standard class 23 = integrity constraint violation; H2 and PostgreSQL both report
        // 23505 for a duplicate key.
        return state != null && state.startsWith("23");
    }
}

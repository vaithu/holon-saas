package com.holonplatform.multitenant.mail.internal;

import com.holonplatform.multitenant.mail.TenantMailLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A {@link TenantMailLock} backed by a lease table in the platform schema.
 *
 * <p>A table was chosen over a database-native advisory lock because it is portable — advisory
 * locks are PostgreSQL-specific and tie themselves to a connection, which does not survive a
 * pooled data source — and because the table is inspectable: an operator can see which node is
 * polling which tenant, and when the lease expires.
 *
 * <p>Acquisition is a conditional UPDATE followed, only if nothing was updated, by an INSERT:
 *
 * <ol>
 *   <li>{@code UPDATE ... WHERE tenant_id = ? AND expires_at &lt;= now} takes over a lease that has
 *       expired. The row lock the database takes for the UPDATE serialises competing nodes, so the
 *       second one to arrive sees a future {@code expires_at} and updates nothing.</li>
 *   <li>{@code INSERT} covers the first time a tenant is ever locked. If another node inserted
 *       first, the primary key rejects this one and the duplicate-key failure <em>is</em> the
 *       answer: the lock is held elsewhere.</li>
 * </ol>
 *
 * <p>This needs no more than READ COMMITTED, and deliberately avoids vendor-specific upsert syntax.
 *
 * <p>The lease must live in the <strong>platform</strong> schema, not a tenant schema: it
 * coordinates across tenants and must be visible to every node regardless of which tenant it is
 * about. Callers are therefore expected to invoke this with no tenant bound to the context, which
 * is how the tenant-aware data source routes to the platform connection.
 */
public class JdbcTenantMailLock implements TenantMailLock {

    private static final Logger LOGGER = LoggerFactory.getLogger(JdbcTenantMailLock.class);

    /** Default name of the lease table. */
    public static final String DEFAULT_TABLE_NAME = "tenant_mail_lock";

    private final JdbcTemplate jdbcTemplate;
    private final String ownerId;
    private final Clock clock;

    private final String updateSql;
    private final String insertSql;
    private final String deleteSql;

    /**
     * @param dataSource the platform data source (not null)
     * @param tableName  the lease table name, or {@code null} for {@value #DEFAULT_TABLE_NAME}
     * @param ownerId    identifies this node in the table, or {@code null} to generate one
     */
    public JdbcTenantMailLock(DataSource dataSource, String tableName, String ownerId) {
        this(new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource must not be null")),
                tableName, ownerId, Clock.systemUTC());
    }

    /**
     * @param jdbcTemplate the template over the platform data source (not null)
     * @param tableName    the lease table name, or {@code null} for {@value #DEFAULT_TABLE_NAME}
     * @param ownerId      identifies this node in the table, or {@code null} to generate one
     * @param clock        the clock used for lease timestamps (not null)
     */
    public JdbcTenantMailLock(JdbcTemplate jdbcTemplate, String tableName, String ownerId, Clock clock) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.ownerId = ownerId == null || ownerId.isBlank() ? defaultOwnerId() : ownerId;

        final String table = validateTableName(tableName);
        this.updateSql = "UPDATE " + table
                + " SET owner = ?, acquired_at = ?, expires_at = ? WHERE tenant_id = ? AND expires_at <= ?";
        this.insertSql = "INSERT INTO " + table
                + " (tenant_id, owner, acquired_at, expires_at) VALUES (?, ?, ?, ?)";
        this.deleteSql = "DELETE FROM " + table + " WHERE tenant_id = ? AND owner = ?";
    }

    /**
     * @return the identifier this node writes into the lease table
     */
    public String getOwnerId() {
        return ownerId;
    }

    @Override
    public Optional<Lease> tryAcquire(String tenantId, Duration leaseDuration) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(leaseDuration, "leaseDuration must not be null");
        if (leaseDuration.isZero() || leaseDuration.isNegative()) {
            throw new IllegalArgumentException("leaseDuration must be positive");
        }

        final LocalDateTime now = LocalDateTime.now(clock);
        final LocalDateTime expiresAt = now.plus(leaseDuration);

        try {
            // Take over an expired lease, if there is a row at all.
            final int updated = jdbcTemplate.update(updateSql, ownerId,
                    Timestamp.valueOf(now), Timestamp.valueOf(expiresAt), tenantId, Timestamp.valueOf(now));
            if (updated > 0) {
                return Optional.of(new JdbcLease(tenantId, expiresAt));
            }
        } catch (DataAccessException e) {
            LOGGER.warn("Could not refresh the mailbox lease of tenant '{}': {}", tenantId, e.getMessage());
            return Optional.empty();
        }

        try {
            // No row yet: this is the first time the tenant has ever been locked.
            jdbcTemplate.update(insertSql, tenantId, ownerId,
                    Timestamp.valueOf(now), Timestamp.valueOf(expiresAt));
            return Optional.of(new JdbcLease(tenantId, expiresAt));
        } catch (DuplicateKeyException e) {
            // Expected and not an error: a row exists and has not expired, so somebody holds it.
            LOGGER.debug("Mailbox of tenant '{}' is being polled by another node, skipping", tenantId);
            return Optional.empty();
        } catch (DataAccessException e) {
            LOGGER.warn("Could not acquire the mailbox lease of tenant '{}': {}", tenantId, e.getMessage());
            return Optional.empty();
        }
    }

    private static String defaultOwnerId() {
        String host;
        try {
            host = java.net.InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            host = "unknown-host";
        }
        // The random suffix distinguishes several instances on one host, and distinguishes a
        // restarted node from the lease its predecessor left behind.
        return host + "/" + UUID.randomUUID().toString().substring(0, 8);
    }

    /**
     * The table name is concatenated into SQL, so it is restricted to identifier characters rather
     * than trusted. It comes from configuration, which is not the same as being safe.
     */
    private static String validateTableName(String tableName) {
        if (tableName == null || tableName.isBlank()) {
            return DEFAULT_TABLE_NAME;
        }
        final String trimmed = tableName.trim();
        if (!trimmed.matches("[A-Za-z_][A-Za-z0-9_$.]*")) {
            throw new IllegalArgumentException("Illegal lease table name: " + tableName);
        }
        return trimmed;
    }

    /** A lease this node holds, released on close. */
    private final class JdbcLease implements Lease {

        private final String tenantId;
        private final LocalDateTime expiresAt;
        private boolean released;

        private JdbcLease(String tenantId, LocalDateTime expiresAt) {
            this.tenantId = tenantId;
            this.expiresAt = expiresAt;
        }

        @Override
        public String tenantId() {
            return tenantId;
        }

        @Override
        public void close() {
            if (released) {
                return;
            }
            released = true;
            if (LocalDateTime.now(clock).isAfter(expiresAt)) {
                // Worth surfacing: the poll outlived its lease, so another node may have started
                // on the same mailbox. The fix is configuration, not code.
                LOGGER.warn("Polling tenant '{}' took longer than its mailbox lease; "
                                + "increase holon.tenant.mail.lock.lease-duration to avoid concurrent polling",
                        tenantId);
            }
            try {
                // Scoped to this owner so an expired-and-retaken lease is never deleted.
                jdbcTemplate.update(deleteSql, tenantId, ownerId);
            } catch (DataAccessException e) {
                // Harmless: the lease expires on its own.
                LOGGER.debug("Could not release the mailbox lease of tenant '{}': {}", tenantId, e.getMessage());
            }
        }
    }
}

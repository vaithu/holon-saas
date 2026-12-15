package com.holonplatform.multitenant.job;

import com.holonplatform.multitenant.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * JDBC-backed {@link JobLock} that coordinates {@code @Scheduled} work across application
 * instances sharing one relational database.
 *
 * <h2>How the lock is taken</h2>
 * <p>A single row per job name lives in {@code job_locks}. Acquiring an unlocked job is an
 * {@code INSERT}; the primary key on {@code lock_name} is the arbiter, so two instances racing
 * on the same job get exactly one winner. Acquiring a job whose previous holder died is a
 * conditional {@code UPDATE ... WHERE lock_name = ? AND expires_at <= ?} — the {@code WHERE}
 * clause is evaluated atomically by the database, so only one of two contenders can take over
 * an expired lease. Both paths are single statements: the lock never relies on
 * read-then-write in application code.
 *
 * <h2>Fail closed</h2>
 * <p>Every database failure ({@link SQLException}, an unreachable pool, a platform-context
 * violation) yields {@link Optional#empty()} with an ERROR log, never an optimistic handle.
 * The {@link JobLock} contract requires that: a caller cannot tell a granted lock from an
 * unknown one if the implementation throws, and a scheduled job that fails closed simply skips
 * this run.
 *
 * <h2>Platform schema</h2>
 * <p>The lock table belongs to the platform (application) schema, not to a tenant schema. The
 * connection is therefore checked out inside {@link TenantContext#callInPlatformScope} — it is
 * safe with the framework's {@code TenantAwareDataSource}, which would otherwise reject a
 * tenant-less connection request.
 *
 * <h2>Lease clock</h2>
 * <p>Expiry comparisons use the application's clock ({@link Instant#now()}). Instances sharing
 * a lock store should have NTP-synchronised clocks; the lock lease should be much longer than
 * the expected clock skew. A lease that is too short for the job's runtime lets a second
 * instance start the job while the first is still running — size it to the worst case, and
 * check {@link JobLockHandle#isHeld()} before committing slow side effects.
 *
 * <h2>Table creation</h2>
 * <p>When {@code autoCreateTable} is {@code true} (the default) the table is created lazily
 * with {@code CREATE TABLE IF NOT EXISTS}, which both H2 and PostgreSQL understand. Production
 * deployments can pre-create the table through their own schema management and pass
 * {@code false} so the application never issues DDL.
 *
 * <h2>Multi-instance concurrency caveat</h2>
 * <p>This strategy relies on a primary key, which exists only once the table has a real
 * database constraint. If you create the table yourself, keep {@code lock_name} a primary key
 * (or a unique constraint); without it, concurrent {@code INSERT}s can both succeed.
 *
 * @since 1.1.0
 */
public class JdbcJobLock implements JobLock {

	private static final Logger log = LoggerFactory.getLogger(JdbcJobLock.class);

	/** Default table name for the lock rows. */
	public static final String DEFAULT_TABLE_NAME = "job_locks";

	private static final Pattern SAFE_IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

	private final DataSource dataSource;
	private final String tableName;
	private final boolean autoCreateTable;
	private final String ownerId;
	private final AtomicBoolean tableEnsured = new AtomicBoolean(false);

	public JdbcJobLock(DataSource dataSource) {
		this(dataSource, DEFAULT_TABLE_NAME, true);
	}

	public JdbcJobLock(DataSource dataSource, String tableName) {
		this(dataSource, tableName, true);
	}

	/**
	 * @param dataSource     platform (application) datasource; must not be null
	 * @param tableName      lock table name (unquoted identifier); must not be null
	 * @param autoCreateTable whether to issue {@code CREATE TABLE IF NOT EXISTS} on first use;
	 *                        {@code false} leaves DDL to the deployment
	 */
	public JdbcJobLock(DataSource dataSource, String tableName, boolean autoCreateTable) {
		this.dataSource = Objects.requireNonNull(dataSource, "dataSource must not be null");
		this.tableName = Objects.requireNonNull(tableName, "tableName must not be null");
		if (!SAFE_IDENTIFIER.matcher(tableName).matches()) {
			// The table name is interpolated into SQL because JDBC has no bind parameter for
			// identifiers; refusing anything but a plain identifier closes that injection vector.
			throw new IllegalArgumentException(
					"tableName must be a plain SQL identifier (letters, digits, underscore): " + tableName);
		}
		this.autoCreateTable = autoCreateTable;
		this.ownerId = UUID.randomUUID().toString();
	}

	@Override
	public boolean isDistributed() {
		return true;
	}

	@Override
	public Optional<JobLockHandle> tryAcquire(String lockName, Duration lease) {
		Objects.requireNonNull(lockName, "lockName must not be null");
		Objects.requireNonNull(lease, "lease must not be null");
		if (lease.isZero() || lease.isNegative()) {
			throw new IllegalArgumentException("lease must be positive");
		}

		Instant now = Instant.now();
		Instant expiresAt = now.plus(lease);

		try (Connection connection = openConnection()) {
			ensureTable(connection);
			try {
				return Optional.of(insertLock(connection, lockName, now, expiresAt));
			} catch (SQLException insertFailure) {
				if (!isConstraintViolation(insertFailure)) {
					throw insertFailure;
				}
				// The row already exists: either another instance holds a live lease, or the
				// previous holder vanished and left an expired one behind.
				if (takeOverExpired(connection, lockName, now, expiresAt)) {
					return Optional.of(new JdbcJobLockHandle(lockName));
				}
				return Optional.empty();
			}
		} catch (SQLException e) {
			// Fail closed: an unreachable or broken lock store means "not granted".
			log.error("Could not acquire job lock '{}' — failing closed", lockName, e);
			return Optional.empty();
		} catch (RuntimeException e) {
			log.error("Could not acquire job lock '{}' — failing closed", lockName, e);
			return Optional.empty();
		}
	}

	private JdbcJobLockHandle insertLock(Connection connection, String lockName,
			Instant now, Instant expiresAt) throws SQLException {
		String sql = "INSERT INTO " + tableName
				+ " (lock_name, owner_id, acquired_at, expires_at) VALUES (?, ?, ?, ?)";
		try (PreparedStatement ps = connection.prepareStatement(sql)) {
			ps.setString(1, lockName);
			ps.setString(2, ownerId);
			ps.setTimestamp(3, Timestamp.from(now));
			ps.setTimestamp(4, Timestamp.from(expiresAt));
			ps.executeUpdate();
		}
		log.debug("Acquired job lock '{}' (lease until {})", lockName, expiresAt);
		return new JdbcJobLockHandle(lockName);
	}

	private boolean takeOverExpired(Connection connection, String lockName,
			Instant now, Instant expiresAt) throws SQLException {
		String sql = "UPDATE " + tableName
				+ " SET owner_id = ?, acquired_at = ?, expires_at = ?"
				+ " WHERE lock_name = ? AND expires_at <= ?";
		try (PreparedStatement ps = connection.prepareStatement(sql)) {
			ps.setString(1, ownerId);
			ps.setTimestamp(2, Timestamp.from(now));
			ps.setTimestamp(3, Timestamp.from(expiresAt));
			ps.setString(4, lockName);
			ps.setTimestamp(5, Timestamp.from(now));
			int updated = ps.executeUpdate();
			if (updated == 1) {
				log.warn("Took over expired job lock '{}' (lease until {})", lockName, expiresAt);
				return true;
			}
			return false;
		}
	}

	private Connection openConnection() throws SQLException {
		try {
			return TenantContext.callInPlatformScope(() -> {
				try {
					return dataSource.getConnection();
				} catch (SQLException e) {
					throw new UncheckedSqlException(e);
				}
			});
		} catch (UncheckedSqlException e) {
			throw e.sqlException;
		}
	}

	private void ensureTable(Connection connection) throws SQLException {
		if (!autoCreateTable || tableEnsured.get()) {
			return;
		}
		String ddl = "CREATE TABLE IF NOT EXISTS " + tableName + " ("
				+ "lock_name VARCHAR(255) NOT NULL PRIMARY KEY, "
				+ "owner_id VARCHAR(255) NOT NULL, "
				+ "acquired_at TIMESTAMP NOT NULL, "
				+ "expires_at TIMESTAMP NOT NULL)";
		try (Statement statement = connection.createStatement()) {
			statement.execute(ddl);
			tableEnsured.set(true);
		} catch (SQLException e) {
			// Retry on the next attempt rather than caching a failed DDL run.
			tableEnsured.set(false);
			throw e;
		}
	}

	private static boolean isConstraintViolation(SQLException e) {
		String state = e.getSQLState();
		// SQL standard class 23 = integrity constraint violation (H2 and PostgreSQL both use
		// 23505 for a unique/primary-key violation).
		return state != null && state.startsWith("23");
	}

	private final class JdbcJobLockHandle implements JobLockHandle {

		private final String lockName;
		private final AtomicBoolean open = new AtomicBoolean(true);

		private JdbcJobLockHandle(String lockName) {
			this.lockName = lockName;
		}

		@Override
		public boolean isHeld() {
			if (!open.get()) {
				return false;
			}
			String sql = "SELECT owner_id, expires_at FROM " + tableName + " WHERE lock_name = ?";
			try (Connection connection = openConnection();
				 PreparedStatement ps = connection.prepareStatement(sql)) {
				ps.setString(1, lockName);
				try (ResultSet rs = ps.executeQuery()) {
					if (!rs.next()) {
						return false;
					}
					String owner = rs.getString("owner_id");
					Timestamp expires = rs.getTimestamp("expires_at");
					return ownerId.equals(owner)
							&& expires != null
							&& !expires.toInstant().isBefore(Instant.now());
				}
			} catch (SQLException | RuntimeException e) {
				log.warn("Could not verify job lock '{}' — treating it as not held: {}",
						lockName, e.getMessage());
				return false;
			}
		}

		@Override
		public void close() {
			if (!open.compareAndSet(true, false)) {
				return;
			}
			String sql = "DELETE FROM " + tableName + " WHERE lock_name = ? AND owner_id = ?";
			try (Connection connection = openConnection();
				 PreparedStatement ps = connection.prepareStatement(sql)) {
				ps.setString(1, lockName);
				ps.setString(2, ownerId);
				ps.executeUpdate();
				log.debug("Released job lock '{}'", lockName);
			} catch (SQLException | RuntimeException e) {
				// Releasing an already-expired lock is a no-op by contract; the lease expires
				// on its own, so only a warning is warranted here.
				log.warn("Could not release job lock '{}' (it will expire on its own): {}",
						lockName, e.getMessage());
			}
		}
	}

	private static final class UncheckedSqlException extends RuntimeException {

		private static final long serialVersionUID = 1L;
		private final SQLException sqlException;

		private UncheckedSqlException(SQLException sqlException) {
			this.sqlException = sqlException;
		}
	}
}

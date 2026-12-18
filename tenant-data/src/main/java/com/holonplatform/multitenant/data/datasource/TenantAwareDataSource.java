package com.holonplatform.multitenant.data.datasource;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.data.TenantDataSourceRegistry;
import com.holonplatform.multitenant.exception.TenantContextException;
import com.holonplatform.multitenant.data.TenantSchemaStrategy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.SmartInitializingSingleton;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Objects;

/**
 * A {@link DataSource} implementation that routes each {@link #getConnection()} call
 * to the correct tenant-specific pool based on the current {@link TenantContext}.
 *
 * <h2>Routing strategies</h2>
 * <ul>
 *   <li><strong>{@link TenantSchemaStrategy#SHARED}</strong> — always routes to
 *       {@code registry.getDataSource(null)}, i.e. one shared DataSource; the provider is
 *       expected to return the same DataSource regardless of tenant id. The framework adds no
 *       {@code tenant_id} discriminator, query predicate, filter or interceptor: row-level
 *       isolation is entirely the application's responsibility.</li>
 *   <li><strong>{@link TenantSchemaStrategy#SCHEMA_PER_TENANT}</strong> — looks up the current
 *       tenant from {@link TenantContext} and delegates to that tenant's pool in
 *       {@link TenantDataSourceRegistry} (one database, one pool per tenant, schema-switch
 *       {@code connectionInitSql}).</li>
 *   <li><strong>{@link TenantSchemaStrategy#DATABASE_PER_TENANT}</strong> — identical
 *       per-tenant routing: the tenant id selects the DataSource returned by the
 *       application-supplied provider, which points at that tenant's own database. This
 *       router does not know or care which physical topology the provider implements;
 *       auto-configuration fails at startup when this strategy is selected without an
 *       application provider.</li>
 * </ul>
 *
 * <h2>No-tenant routing — fail closed by default</h2>
 * <p>When {@link TenantContext} is empty, this router does <strong>not</strong> silently fall
 * back to the platform/bootstrap pool: a lost tenant context would otherwise become a silent
 * read/write against the wrong schema (or, under {@code DATABASE_PER_TENANT}, the wrong tenant
 * database), which is one of the most dangerous failure modes in a multi-tenant system.
 * Instead:
 * <ul>
 *   <li>{@link TenantContext#isPlatformScope()} is {@code true} — legitimate platform-schema
 *       access (sign-up, onboarding, tenant administration) explicitly wrapped in
 *       {@code TenantContext.runInPlatformScope}/{@code callInPlatformScope} — routes to
 *       {@code registry.getDataSource(null)}.</li>
 *   <li>a tenant is bound — routes to that tenant's pool.</li>
 *   <li>neither — throws {@link TenantContextException}.</li>
 * </ul>
 *
 * <p>The previous fallback behaviour is still available for applications that need it by
 * setting {@code holon.tenant.data.fail-on-missing-context=false} (see
 * {@link #setFailOnMissingContext(boolean)}). That opt-out is documented as unsafe: every
 * context loss then reads and writes the platform schema.
 *
 * <h2>Application startup</h2>
 * <p>Infrastructure bootstraps <em>before</em> any request exists and legitimately needs the
 * platform connection: Hibernate obtains one to determine the dialect while the
 * {@code EntityManagerFactory} is being built, and Flyway migrates the platform schema. Neither
 * can be wrapped in {@code TenantContext.runInPlatformScope(...)} by application code. The
 * auto-configuration therefore opens a startup window ({@link #setStartupPhase(boolean)}) that
 * routes such calls to the platform pool, and closes it as soon as all singletons have been
 * created ({@link #afterSingletonsInstantiated()}). Outside that window — i.e. for every request,
 * scheduled task and background thread of a running application — a missing tenant context fails
 * closed.
 *
 * <h2>Registration</h2>
 * <p>Register this bean as {@code @Primary DataSource} so that Spring, JPA providers,
 * Flyway, and other framework tools all use it automatically:
 * <pre>{@code
 * @Bean @Primary
 * public DataSource dataSource(TenantAwareDataSource router) {
 *     return router;
 * }
 * }</pre>
 */
public class TenantAwareDataSource implements DataSource, SmartInitializingSingleton {

	private static final Logger log = LoggerFactory.getLogger(TenantAwareDataSource.class);

	private final TenantSchemaStrategy     strategy;
	private final TenantDataSourceRegistry registry;

	/**
	 * Whether a connection request with no tenant bound and no platform-scope marker is
	 * rejected ({@code true}, the default) instead of falling back to the platform/bootstrap
	 * pool. Configurable via {@code holon.tenant.data.fail-on-missing-context}.
	 */
	private boolean failOnMissingContext = true;

	/**
	 * Whether the application context is still starting up, in which case a connection request
	 * with no tenant and no platform scope is routed to the platform/bootstrap pool (Hibernate
	 * dialect detection, platform Flyway migrations). Closed automatically by
	 * {@link #afterSingletonsInstantiated()}.
	 */
	private volatile boolean startupPhase;

	/**
	 * Full constructor.
	 *
	 * @param strategy data isolation strategy; must not be null
	 * @param registry per-tenant DataSource registry; must not be null. For
	 *                 {@link TenantSchemaStrategy#SCHEMA_PER_TENANT} it caches one pool per
	 *                 tenant; for {@link TenantSchemaStrategy#DATABASE_PER_TENANT} it caches the
	 *                 application provider's DataSource per tenant (each pointing at that
	 *                 tenant's database); for {@link TenantSchemaStrategy#SHARED} its answer
	 *                 for {@code null} is the single shared DataSource.
	 */
	public TenantAwareDataSource(TenantSchemaStrategy strategy, TenantDataSourceRegistry registry) {
		this.strategy = Objects.requireNonNull(strategy, "strategy must not be null");
		this.registry = Objects.requireNonNull(registry, "registry must not be null");
	}

	/**
	 * Controls whether a connection request with neither a bound tenant nor a platform-scope
	 * marker fails with {@link TenantContextException} ({@code true}, the default) or falls back
	 * to the platform/bootstrap pool ({@code false}, the legacy behaviour — unsafe; only for
	 * applications that deliberately rely on the old fallback).
	 *
	 * <p>Corresponds to {@code holon.tenant.data.fail-on-missing-context}.
	 */
	public void setFailOnMissingContext(boolean failOnMissingContext) {
		this.failOnMissingContext = failOnMissingContext;
	}

	/** Returns whether missing tenant context fails closed. Default: {@code true}. */
	public boolean isFailOnMissingContext() {
		return failOnMissingContext;
	}

	/**
	 * Opens ({@code true}) or closes ({@code false}) the application-startup window during which a
	 * connection request with neither a bound tenant nor a platform-scope marker is served by the
	 * platform/bootstrap pool instead of failing.
	 *
	 * <p>Opened by {@code TenantDataAutoConfiguration} when the bean is created and closed by
	 * {@link #afterSingletonsInstantiated()} — i.e. before the context is refreshed and before any
	 * request, scheduled task or {@code ApplicationRunner} can run. Default: {@code false} (fail
	 * closed), so a router built by hand outside Spring never opens the window implicitly.
	 */
	public void setStartupPhase(boolean startupPhase) {
		this.startupPhase = startupPhase;
	}

	/** Returns whether the application-startup window is currently open. Default: {@code false}. */
	public boolean isStartupPhase() {
		return startupPhase;
	}

	/**
	 * Closes the startup window once every singleton bean has been created — the point at which
	 * infrastructure bootstrap (JPA, Flyway, ...) is complete.
	 */
	@Override
	public void afterSingletonsInstantiated() {
		if (startupPhase) {
			startupPhase = false;
			log.debug("Application startup finished — the tenant router now fails closed on a missing tenant context");
		}
	}

	// -------------------------------------------------------------------------
	// DataSource implementation
	// -------------------------------------------------------------------------

	@Override
	public Connection getConnection() throws SQLException {
		return resolveDataSource().getConnection();
	}

	@Override
	public Connection getConnection(String username, String password) throws SQLException {
		return resolveDataSource().getConnection(username, password);
	}

	@Override
	public PrintWriter getLogWriter() throws SQLException {
		return resolveDataSource().getLogWriter();
	}

	@Override
	public void setLogWriter(PrintWriter out) throws SQLException {
		resolveDataSource().setLogWriter(out);
	}

	@Override
	public void setLoginTimeout(int seconds) throws SQLException {
		resolveDataSource().setLoginTimeout(seconds);
	}

	@Override
	public int getLoginTimeout() throws SQLException {
		return resolveDataSource().getLoginTimeout();
	}

	@Override
	public java.util.logging.Logger getParentLogger() throws SQLFeatureNotSupportedException {
		return resolveDataSource().getParentLogger();
	}

	@Override
	public <T> T unwrap(Class<T> iface) throws SQLException {
		return resolveDataSource().unwrap(iface);
	}

	@Override
	public boolean isWrapperFor(Class<?> iface) throws SQLException {
		return resolveDataSource().isWrapperFor(iface);
	}

	// -------------------------------------------------------------------------
	// Routing logic
	// -------------------------------------------------------------------------

	/**
	 * Determines which DataSource to use for the current thread:
	 * <ul>
	 *   <li>SHARED — {@code registry.getDataSource(null)}; one shared DataSource, no
	 *       tenant-level isolation applied by the framework</li>
	 *   <li>SCHEMA_PER_TENANT / DATABASE_PER_TENANT and in platform scope —
	 *       {@code registry.getDataSource(null)} (explicit platform/bootstrap connection)</li>
	 *   <li>SCHEMA_PER_TENANT / DATABASE_PER_TENANT with a bound tenant — that tenant's
	 *       DataSource from the registry: a schema-per-tenant pool, or the database-per-tenant
	 *       connection supplied by the application's provider</li>
	 *   <li>SCHEMA_PER_TENANT / DATABASE_PER_TENANT with neither — throws
	 *       {@link TenantContextException}, unless
	 *       {@link #setFailOnMissingContext(boolean) failOnMissingContext} is disabled or the
	 *       {@link #setStartupPhase(boolean) startup window} is still open</li>
	 * </ul>
	 */
	DataSource resolveDataSource() {
		if (strategy == TenantSchemaStrategy.SHARED) {
			return registry.getDataSource(null);
		}

		if (TenantContext.isPlatformScope()) {
			log.trace("Platform scope active — routing to the platform/bootstrap connection");
			return registry.getDataSource(null);
		}

		// peekTenantId() avoids allocating Optional objects on this hot JDBC path.
		// At 10k concurrent users each issuing multiple queries, this saves millions
		// of short-lived Optional allocations per second vs currentTenantId().
		String tenantId = TenantContext.peekTenantId();
		if (tenantId != null) {
			log.trace("Routing to DataSource for tenant '{}'", tenantId);
			return registry.getDataSource(tenantId);
		}

		if (startupPhase) {
			log.debug("Application startup in progress — routing to the platform/bootstrap connection");
			return registry.getDataSource(null);
		}

		if (failOnMissingContext) {
			throw new TenantContextException(
					"No tenant context bound and no platform scope active. Refusing to route to the "
					+ "platform/bootstrap connection because that would silently read or write the wrong "
					+ "schema (or, under DATABASE_PER_TENANT, the wrong tenant database). "
					+ "Bind a tenant via TenantContext, wrap legitimate platform-schema access in "
					+ "TenantContext.runInPlatformScope(...), or (unsafe) set "
					+ "'holon.tenant.data.fail-on-missing-context=false' to restore the old fallback.");
		}
		log.warn("No tenant in context and fail-on-missing-context is disabled — using the "
				+ "platform/bootstrap connection as a fallback");
		return registry.getDataSource(null);
	}

	/** Returns the configured strategy. */
	public TenantSchemaStrategy getStrategy() {
		return strategy;
	}

	/** Returns the registry backing this router. */
	public TenantDataSourceRegistry getRegistry() {
		return registry;
	}
}


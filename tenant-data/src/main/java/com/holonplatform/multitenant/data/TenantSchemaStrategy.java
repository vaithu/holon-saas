package com.holonplatform.multitenant.data;

/**
 * Describes how tenant data is physically stored at the database level, and what the
 * framework actually does for each strategy.
 *
 * <p>A strategy is a deployment-wide choice ({@code holon.tenant.data.schema-strategy}).
 * The framework never switches strategy per request and never rewrites application queries.
 *
 * <table border="1">
 *   <tr><th>Strategy</th><th>Physical layout</th><th>What the framework does</th><th>What the application owns</th></tr>
 *   <tr>
 *     <td>{@link #SHARED}</td>
 *     <td>All tenants share one schema in one database.</td>
 *     <td>Routes every connection to the platform/shared DataSource
 *         ({@code registry.getDataSource(null)}) and applies the framework's tenant-schema
 *         migrations to that one schema at startup
 *         ({@link com.holonplatform.multitenant.data.migration.SharedSchemaInitializer}).
 *         <strong>No discriminator column, query predicate, filter or interceptor is added.</strong></td>
 *     <td>All tenant isolation: the {@code tenant_id} column and every predicate, insert,
 *         update and delete that reads or writes it.</td>
 *   </tr>
 *   <tr>
 *     <td>{@link #SCHEMA_PER_TENANT}</td>
 *     <td>One schema per tenant inside one database.</td>
 *     <td>Default {@link com.holonplatform.jdbc.TenantDataSourceProvider} (built from
 *         {@code spring.datasource.*}) creates one HikariCP pool per tenant with the
 *         schema-switch {@code connectionInitSql}; routes each request by
 *         {@link com.holonplatform.multitenant.TenantContext}; Flyway migrations create and
 *         populate each tenant schema.</td>
 *     <td>Database connection settings; a custom schema naming convention if the default
 *         {@link SchemaNameResolver} does not fit.</td>
 *   </tr>
 *   <tr>
 *     <td>{@link #DATABASE_PER_TENANT}</td>
 *     <td>One database per tenant.</td>
 *     <td>Routes by tenant exactly like {@code SCHEMA_PER_TENANT} and runs Flyway against
 *         the provider-supplied tenant connection. <strong>No default provider</strong>:
 *         startup fails closed unless the application declares its own
 *         {@link com.holonplatform.jdbc.TenantDataSourceProvider} bean.</td>
 *     <td>Per-tenant connection details and database ownership: provisioning, credentials
 *         and dropping each tenant database. Migrations run against the tenant database's
 *         default schema.</td>
 *   </tr>
 * </table>
 */
public enum TenantSchemaStrategy {

	/**
	 * All tenants share a single schema. The framework adds no tenant discriminator
	 * enforcement: it neither injects a {@code tenant_id} predicate nor provides a filter or
	 * interceptor. Isolation is entirely the application's responsibility — every query the
	 * application writes must scope itself to the current tenant.
	 *
	 * <p>No per-tenant DataSource or pool is created: the router always asks the registry for
	 * the platform/shared DataSource ({@code getDataSource(null)}).
	 *
	 * <p>Because every tenant's rows live in that one schema, the framework's tenant-schema
	 * migrations are applied to it once at startup by
	 * {@link com.holonplatform.multitenant.data.migration.SharedSchemaInitializer}, in their own
	 * Flyway history table ({@code tenant_shared_schema_history}). An application that keeps those
	 * tables somewhere else switches that off with
	 * {@code holon.tenant.data.shared-migration.enabled=false} and owns them itself. Creating the
	 * tables adds no isolation: every query the application writes must still scope itself to the
	 * current tenant.
	 */
	SHARED,

	/**
	 * Each tenant owns a dedicated schema within the same database instance.
	 *
	 * <p>With the framework's default provider, each active tenant gets a dedicated HikariCP
	 * pool whose {@code connectionInitSql} switches the schema at connection checkout time,
	 * so no cross-tenant schema leakage can occur. {@link SchemaNameResolver} maps tenant ids
	 * to schema names (default prefix {@code tenant_}), and Flyway migrations create the
	 * tenant schema and populate it.
	 *
	 * <p>This is the default strategy and the only one the framework fully auto-configures.
	 */
	SCHEMA_PER_TENANT,

	/**
	 * Each tenant owns a dedicated database instance (or catalog).
	 *
	 * <p>The framework cannot derive per-tenant database connections from
	 * {@code spring.datasource.*}, so the application <strong>must</strong> declare a
	 * {@link com.holonplatform.jdbc.TenantDataSourceProvider} bean returning connection
	 * details for each tenant database. Without one, startup fails closed rather than
	 * silently falling back to schema-per-tenant.
	 *
	 * <p>Once supplied, routing is the same as {@code SCHEMA_PER_TENANT} (the router passes
	 * the current tenant id to the registry). The application also owns each tenant
	 * database's lifecycle (creation, credentials, dropping); migrations run against the
	 * tenant's provider-supplied DataSource and land in that database's default schema.
	 * {@link SchemaNameResolver} is a schema-per-tenant concept and is not used to select
	 * the migration target here.
	 */
	DATABASE_PER_TENANT
}

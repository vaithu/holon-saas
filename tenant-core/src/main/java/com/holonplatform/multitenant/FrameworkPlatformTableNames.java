package com.holonplatform.multitenant;

import java.util.Set;

/**
 * The exact set of table names the framework creates in the <em>platform</em> schema, through its
 * own Flyway scripts on the {@code db/platform-migration/} classpath location.
 *
 * <h2>Platform schema and tenant schema</h2>
 * <p>The framework's tenant-scoped tables are created in every tenant schema by the scripts in
 * {@code db/tenant-migration/} and are listed in {@link FrameworkReservedTableNames}. The tables
 * here are the other half: the ones the framework addresses in platform scope, which no tenant
 * schema can provide. An application owns the platform {@code tenant} table (and its
 * element-collection tables) and every table of its own; it must not create a table with one of
 * these names in the platform schema.
 *
 * <h2>Usage</h2>
 * <pre>{@code
 * @Test
 * void myPlatformTablesDoNotCollideWithFrameworkTables() {
 *     Set<String> myTables = Set.of("crm_account", "operator_account");
 *     assertThat(myTables).doesNotContainAnyElementsOf(FrameworkPlatformTableNames.ALL);
 * }
 * }</pre>
 *
 * <p><strong>Keeping this list in sync:</strong> {@code tenant-core} has a test
 * ({@code FrameworkPlatformTableNamesSyncTest}) that parses the actual platform migration script
 * and asserts the table names found there exactly match {@link #ALL}. A script that adds, renames
 * or removes a table fails that test until this list is updated.
 */
public final class FrameworkPlatformTableNames {

	private FrameworkPlatformTableNames() {
	}

	/** Cluster-wide scheduled-job exclusion ({@code JobLockEntity}). Also created in every tenant schema. */
	public static final Set<String> JOB_LOCKS = Set.of("job_locks");

	/** The latest recorded run of every scheduled job ({@code JobRunEntity}). */
	public static final Set<String> JOB_RUNS = Set.of("tenant_job_run");

	/** Every table this framework creates in the platform schema. */
	public static final Set<String> ALL = Set.of("job_locks", "tenant_job_run");
}

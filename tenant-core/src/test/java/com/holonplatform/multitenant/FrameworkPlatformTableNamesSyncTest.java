package com.holonplatform.multitenant;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Guards {@link FrameworkPlatformTableNames} against drifting out of sync with the platform
 * migration scripts that actually create those tables.
 *
 * <p>The tenant-side equivalent lives in {@code tenant-onboarding}, because that is where the
 * tenant scripts are; the platform scripts ship in {@code tenant-core} itself, so the guard lives
 * here.
 */
class FrameworkPlatformTableNamesSyncTest {

	private static final Pattern CREATE_TABLE = Pattern.compile(
			"CREATE\\s+TABLE\\s+IF\\s+NOT\\s+EXISTS\\s+(\\w+)", Pattern.CASE_INSENSITIVE);

	@Test
	void platformTables_matchActualMigrationScripts() throws IOException {
		Set<String> tablesInScripts = new LinkedHashSet<>();
		tablesInScripts.addAll(tableNamesIn("db/platform-migration/V1__platform_operations.sql"));
		tablesInScripts.addAll(tableNamesIn("db/platform-migration/V2__platform_operator_tables.sql"));

		assertThat(tablesInScripts).isEqualTo(FrameworkPlatformTableNames.ALL);
	}

	@Test
	void operatorTables_matchTheOperatorScript() throws IOException {
		Set<String> tablesInScript = tableNamesIn("db/platform-migration/V2__platform_operator_tables.sql");

		assertThat(tablesInScript).isEqualTo(FrameworkPlatformTableNames.OPERATOR_TABLES);
	}

	@Test
	void all_isUnionOfEveryPerScriptSet() {
		assertThat(FrameworkPlatformTableNames.ALL)
				.containsAll(FrameworkPlatformTableNames.JOB_LOCKS)
				.containsAll(FrameworkPlatformTableNames.JOB_RUNS)
				.containsAll(FrameworkPlatformTableNames.OPERATOR_TABLES)
				.hasSize(FrameworkPlatformTableNames.JOB_LOCKS.size()
						+ FrameworkPlatformTableNames.JOB_RUNS.size()
						+ FrameworkPlatformTableNames.OPERATOR_TABLES.size());
	}

	@Test
	void jobLocks_isAlsoCreatedInEveryTenantSchema() {
		// The lock table exists on both sides on purpose: a job bound to a tenant addresses the
		// tenant's copy, and the cluster-wide lock addresses the platform's.
		assertThat(FrameworkReservedTableNames.ALL).contains("job_locks");
	}

	private static Set<String> tableNamesIn(String resource) throws IOException {
		Set<String> names = new LinkedHashSet<>();
		try (InputStream in = FrameworkPlatformTableNamesSyncTest.class.getClassLoader()
				.getResourceAsStream(resource)) {
			assertThat(in).as("migration script %s is on the classpath", resource).isNotNull();
			try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
				String line;
				while ((line = reader.readLine()) != null) {
					Matcher matcher = CREATE_TABLE.matcher(line);
					if (matcher.find()) {
						names.add(matcher.group(1));
					}
				}
			}
		}
		return names;
	}
}
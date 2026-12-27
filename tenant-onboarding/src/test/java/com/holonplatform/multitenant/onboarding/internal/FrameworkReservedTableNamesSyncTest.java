package com.holonplatform.multitenant.onboarding.internal;

import com.holonplatform.multitenant.FrameworkReservedTableNames;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.*;

/**
 * Guards {@link FrameworkReservedTableNames} — a constant list declared in {@code tenant-core}
 * — against drifting out of sync with the actual Flyway migration scripts that create those
 * tables, which live here in {@code tenant-onboarding} (the module {@code tenant-core}
 * intentionally does not depend on).
 *
 * <p>This test parses the real {@code classpath:db/tenant-migration/V1__tenant_baseline.sql} and
 * {@code V1.1__tenant_framework_module_tables.sql} scripts for {@code CREATE TABLE ...} table
 * names and asserts they exactly match {@link FrameworkReservedTableNames#BASELINE} and
 * {@link FrameworkReservedTableNames#MODULE_TABLES} respectively. If a future migration script
 * adds, renames, or removes a table, this test fails until {@code FrameworkReservedTableNames}
 * is updated to match — the two can never legitimately diverge.
 */
class FrameworkReservedTableNamesSyncTest {

	private static final Pattern CREATE_TABLE = Pattern.compile(
			"CREATE\\s+TABLE\\s+IF\\s+NOT\\s+EXISTS\\s+(\\w+)", Pattern.CASE_INSENSITIVE);

	@Test
	void baseline_matchesActualMigrationScript() throws IOException {
		Set<String> tablesInScript = tableNamesIn("db/tenant-migration/V1__tenant_baseline.sql");

		assertThat(tablesInScript).isEqualTo(FrameworkReservedTableNames.BASELINE);
	}

	@Test
	void moduleTables_matchActualMigrationScript() throws IOException {
		Set<String> tablesInScript = tableNamesIn("db/tenant-migration/V1.1__tenant_framework_module_tables.sql");

		assertThat(tablesInScript).isEqualTo(FrameworkReservedTableNames.MODULE_TABLES);
	}

	@Test
	void identityTables_matchActualMigrationScripts() throws IOException {
		Set<String> tablesInScript = new LinkedHashSet<>();
		tablesInScript.addAll(tableNamesIn("db/tenant-migration/V1.2__identity_access.sql"));
		tablesInScript.addAll(tableNamesIn("db/tenant-migration/V1.3__api_keys_and_sessions.sql"));

		assertThat(tablesInScript).isEqualTo(FrameworkReservedTableNames.IDENTITY_TABLES);
	}

	@Test
	void lifecycleTables_matchActualMigrationScript() throws IOException {
		Set<String> tablesInScript = tableNamesIn("db/tenant-migration/V1.4__tenant_lifecycle.sql");

		assertThat(tablesInScript).isEqualTo(FrameworkReservedTableNames.LIFECYCLE_TABLES);
	}

	@Test
	void billingTables_matchActualMigrationScript() throws IOException {
		Set<String> tablesInScript = tableNamesIn("db/tenant-migration/V1.5__billing_metering.sql");

		assertThat(tablesInScript).isEqualTo(FrameworkReservedTableNames.BILLING_TABLES);
	}

	@Test
	void checkoutTables_matchActualMigrationScript() throws IOException {
		Set<String> tablesInScript = tableNamesIn("db/tenant-migration/V1.8__billing_receipts_and_upgrades.sql");

		assertThat(tablesInScript).isEqualTo(FrameworkReservedTableNames.CHECKOUT_TABLES);
	}

	@Test
	void refundTables_matchActualMigrationScript() throws IOException {
		Set<String> tablesInScript = tableNamesIn("db/tenant-migration/V1.9__billing_refunds.sql");

		assertThat(tablesInScript).isEqualTo(FrameworkReservedTableNames.REFUND_TABLES);
	}

	@Test
	void operationsTables_matchActualMigrationScript() throws IOException {
		Set<String> tablesInScript = tableNamesIn("db/tenant-migration/V1.6__operations.sql");

		assertThat(tablesInScript).isEqualTo(FrameworkReservedTableNames.OPERATIONS_TABLES);
	}

	@Test
	void auditTables_matchActualMigrationScript() throws IOException {
		Set<String> tablesInScript = tableNamesIn("db/tenant-migration/V1.7__audit_chain_head.sql");

		assertThat(tablesInScript).isEqualTo(FrameworkReservedTableNames.AUDIT_TABLES);
	}

	@Test
	void all_containsEveryScriptTable() throws IOException {
		Set<String> everyTableInScripts = new LinkedHashSet<>();
		for (String script : new String[] {
				"db/tenant-migration/V1__tenant_baseline.sql",
				"db/tenant-migration/V1.1__tenant_framework_module_tables.sql",
				"db/tenant-migration/V1.2__identity_access.sql",
				"db/tenant-migration/V1.3__api_keys_and_sessions.sql",
				"db/tenant-migration/V1.4__tenant_lifecycle.sql",
				"db/tenant-migration/V1.5__billing_metering.sql",
				"db/tenant-migration/V1.6__operations.sql",
				"db/tenant-migration/V1.7__audit_chain_head.sql",
				"db/tenant-migration/V1.8__billing_receipts_and_upgrades.sql",
				"db/tenant-migration/V1.9__billing_refunds.sql" }) {
			everyTableInScripts.addAll(tableNamesIn(script));
		}

		assertThat(FrameworkReservedTableNames.ALL).isEqualTo(everyTableInScripts);
	}

	private static Set<String> tableNamesIn(String classpathResource) throws IOException {
		Set<String> tableNames = new LinkedHashSet<>();
		try (InputStream in = FrameworkReservedTableNamesSyncTest.class.getClassLoader()
				.getResourceAsStream(classpathResource)) {
			assertThat(in).as("classpath resource " + classpathResource).isNotNull();
			try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
				String sql = reader.lines().reduce("", (a, b) -> a + "\n" + b);
				Matcher matcher = CREATE_TABLE.matcher(sql);
				while (matcher.find()) {
					tableNames.add(matcher.group(1).toLowerCase());
				}
			}
		}
		return tableNames;
	}
}

package com.holonplatform.multitenant.onboarding.internal;

import com.holonplatform.multitenant.lifecycle.FrameworkTenantTables;
import com.holonplatform.multitenant.lifecycle.TenantTableDescriptor;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.*;

/**
 * Guards {@link FrameworkTenantTables} against drifting from the real tenant-schema Flyway
 * scripts: every table created by a {@code V1*.sql} script must be either declared in
 * {@link FrameworkTenantTables#ALL} or listed in {@link FrameworkTenantTables#EXCLUDED}, and each
 * declared descriptor's {@code tenantColumn} must match whether the script's {@code CREATE TABLE}
 * really defines that column.
 */
class FrameworkTenantTablesSyncTest {

	private static final Pattern CREATE_TABLE = Pattern.compile(
			"CREATE\\s+TABLE\\s+IF\\s+NOT\\s+EXISTS\\s+(\\w+)\\s*\\(", Pattern.CASE_INSENSITIVE);

	private static final Pattern COLUMN_NAME = Pattern.compile("^([A-Za-z_][A-Za-z0-9_]*)");

	@Test
	void everyScriptTable_isDeclaredOrExplicitlyExcluded() throws Exception {
		Map<String, Set<String>> scriptTables = allScriptTables();
		Set<String> declared = declaredTableNames();
		Set<String> excluded = FrameworkTenantTables.EXCLUDED.keySet();

		for (String table : scriptTables.keySet()) {
			assertThat(declared.contains(table) || excluded.contains(table))
					.as("table '%s' from the tenant migration scripts must be declared in "
							+ "FrameworkTenantTables.ALL or listed in FrameworkTenantTables.EXCLUDED", table)
					.isTrue();
		}
		assertThat(declared).doesNotContainAnyElementsOf(excluded);

		Set<String> union = new LinkedHashSet<>(declared);
		union.addAll(excluded);
		assertThat(union).isEqualTo(scriptTables.keySet());
	}

	@Test
	void platformTables_matchThePlatformOperatorScript() throws Exception {
		// The platform script ships inside the tenant-core JAR, so it is read as a stream: a
		// classpath URL inside a JAR has no file-system Path.
		URL script = FrameworkTenantTablesSyncTest.class.getClassLoader()
				.getResource("db/platform-migration/V2__platform_operator_tables.sql");
		assertThat(script).as("classpath resource db/platform-migration/V2__platform_operator_tables.sql")
				.isNotNull();
		Map<String, Set<String>> scriptTables = tableColumnsIn(script);

		Set<String> declared = FrameworkTenantTables.PLATFORM.stream()
				.map(TenantTableDescriptor::tableName)
				.collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));

		assertThat(declared).isEqualTo(scriptTables.keySet());
		for (TenantTableDescriptor descriptor : FrameworkTenantTables.PLATFORM) {
			assertThat(descriptor.tenantColumn())
					.as("operator table '%s' must declare a tenant column", descriptor.tableName())
					.isNotNull();
			assertThat(scriptTables.get(descriptor.tableName()))
					.as("operator table '%s' must exist in the platform script", descriptor.tableName())
					.contains(descriptor.tenantColumn().toLowerCase(Locale.ROOT));
		}
	}

	@Test
	void declaredTenantColumns_matchTheCreateTableColumns() throws Exception {
		Map<String, Set<String>> scriptTables = allScriptTables();

		for (TenantTableDescriptor descriptor : FrameworkTenantTables.ALL) {
			Set<String> columns = scriptTables.get(descriptor.tableName());
			assertThat(columns)
					.as("table '%s' declared in FrameworkTenantTables.ALL must exist in the scripts",
							descriptor.tableName())
					.isNotNull();
			if (descriptor.tenantColumn() != null) {
				assertThat(columns)
						.as("table '%s' declares tenant column '%s'",
								descriptor.tableName(), descriptor.tenantColumn())
						.contains(descriptor.tenantColumn().toLowerCase(Locale.ROOT));
			} else {
				assertThat(columns)
						.as("schema-scoped table '%s' must not define a tenant_id column",
								descriptor.tableName())
						.doesNotContain("tenant_id");
			}
		}
	}

	// -------------------------------------------------------------------------
	// Parsing
	// -------------------------------------------------------------------------

	private static Map<String, Set<String>> allScriptTables() throws Exception {
		Map<String, Set<String>> tables = new LinkedHashMap<>();
		for (Path script : v1Scripts()) {
			for (Map.Entry<String, Set<String>> entry : tableColumnsIn(script).entrySet()) {
				assertThat(tables.putIfAbsent(entry.getKey(), entry.getValue()))
						.as("table '%s' created more than once across V1*.sql scripts", entry.getKey())
						.isNull();
			}
		}
		assertThat(tables).as("tables created by db/tenant-migration/V1*.sql").isNotEmpty();
		return tables;
	}

	private static List<Path> v1Scripts() throws Exception {
		URL location = FrameworkTenantTablesSyncTest.class.getClassLoader()
				.getResource("db/tenant-migration");
		assertThat(location).as("classpath resource db/tenant-migration").isNotNull();
		Path directory = Path.of(location.toURI());
		try (Stream<Path> files = Files.list(directory)) {
			List<Path> scripts = files
					.filter(path -> {
						String name = path.getFileName().toString();
						return name.startsWith("V1") && name.endsWith(".sql");
					})
					.sorted()
					.toList();
			assertThat(scripts).as("V1*.sql scripts in db/tenant-migration").isNotEmpty();
			return scripts;
		}
	}

	/**
	 * Parses every {@code CREATE TABLE IF NOT EXISTS} block in the script and returns the table's
	 * column names (lowercased). Constraint clauses and comments are skipped; the scripts format
	 * each column definition on its own line.
	 */
	private static Map<String, Set<String>> tableColumnsIn(Path script) throws IOException {
		try (Stream<String> lines = Files.lines(script, StandardCharsets.UTF_8)) {
			return tableColumnsIn(lines);
		}
	}

	/** The same parse over a classpath resource, which may live inside a JAR. */
	private static Map<String, Set<String>> tableColumnsIn(URL script) throws IOException {
		try (BufferedReader reader = new BufferedReader(
				new InputStreamReader(script.openStream(), StandardCharsets.UTF_8))) {
			return tableColumnsIn(reader.lines());
		}
	}

	private static Map<String, Set<String>> tableColumnsIn(Stream<String> scriptLines) {
		Map<String, Set<String>> tables = new LinkedHashMap<>();
		Set<String> columns = null;
		for (String raw : (Iterable<String>) scriptLines::iterator) {
			String line = raw.trim();
			if (line.isEmpty() || line.startsWith("--")) {
				continue;
			}
			if (columns == null) {
				Matcher matcher = CREATE_TABLE.matcher(line);
				if (matcher.find()) {
					columns = new LinkedHashSet<>();
					tables.put(matcher.group(1).toLowerCase(Locale.ROOT), columns);
				}
				continue;
			}
			if (line.startsWith(")")) {
				columns = null;
				continue;
			}
			String definition = line.endsWith(",")
					? line.substring(0, line.length() - 1).trim()
					: line;
			String upper = definition.toUpperCase(Locale.ROOT);
			if (upper.startsWith("CONSTRAINT ") || upper.startsWith("PRIMARY KEY")
					|| upper.startsWith("UNIQUE ") || upper.startsWith("CHECK ")
					|| upper.startsWith("FOREIGN KEY")) {
				continue;
			}
			Matcher column = COLUMN_NAME.matcher(definition);
			if (column.find()) {
				columns.add(column.group(1).toLowerCase(Locale.ROOT));
			}
		}
		return tables;
	}

	private static Set<String> declaredTableNames() {
		Set<String> declared = new LinkedHashSet<>();
		for (TenantTableDescriptor descriptor : FrameworkTenantTables.ALL) {
			declared.add(descriptor.tableName());
		}
		return declared;
	}
}

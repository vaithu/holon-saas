package com.holonplatform.multitenant.lifecycle;

import com.holonplatform.multitenant.FrameworkReservedTableNames;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.*;

/**
 * Guards {@link FrameworkTenantTables} against drifting from the reserved table inventory in
 * {@link FrameworkReservedTableNames}: every reserved table must be either declared as tenant
 * data or explicitly excluded with a reason, and never both.
 */
class FrameworkTenantTablesTest {

	@Test
	void declaredAndExcludedTables_coverEveryReservedTable_exactlyOnce() {
		List<String> declaredNames = FrameworkTenantTables.ALL.stream()
				.map(TenantTableDescriptor::tableName)
				.toList();
		Set<String> declared = new LinkedHashSet<>(declaredNames);
		Set<String> excluded = FrameworkTenantTables.EXCLUDED.keySet();

		assertThat(declaredNames).doesNotHaveDuplicates();
		assertThat(declared).doesNotContainAnyElementsOf(excluded);

		Set<String> union = new LinkedHashSet<>(declared);
		union.addAll(excluded);
		assertThat(union).isEqualTo(FrameworkReservedTableNames.ALL);
	}
}

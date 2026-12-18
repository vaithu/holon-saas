package com.holonplatform.multitenant.admin;

import com.holonplatform.multitenant.admin.internal.TenantTableDataPurger;
import com.holonplatform.multitenant.lifecycle.TenantTableDataAccess;
import com.holonplatform.multitenant.lifecycle.TenantTableDescriptor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The bridge between {@link TenantTableDataAccess} and the offboarding purger SPI must delegate
 * capability faithfully and surface uncovered tables when an erasure fails.
 */
class TenantTableDataPurgerTest {

	private static TenantTableDataAccess access(boolean canErase, List<String> uncovered,
			Exception eraseFailure) {
		return new TenantTableDataAccess() {
			@Override
			public List<TenantTableDescriptor> tables() {
				return List.of(TenantTableDescriptor.of("tenant_users", "tenant_id", "tenant-users"));
			}

			@Override
			public boolean canErase(String tenantId) {
				return canErase;
			}

			@Override
			public List<String> uncoveredTables(String tenantId) {
				return uncovered;
			}

			@Override
			public int erase(String tenantId) throws Exception {
				if (eraseFailure != null) {
					throw eraseFailure;
				}
				return 3;
			}

			@Override
			public Map<String, List<Map<String, Object>>> readDatasets(String tenantId) {
				return Map.of();
			}
		};
	}

	@Test
	@DisplayName("canPurge delegates to canErase so an incapable data access is not a participant")
	void capabilityDelegatesToDataAccess() {
		assertThat(new TenantTableDataPurger(access(true, List.of(), null)).canPurge("acme")).isTrue();
		assertThat(new TenantTableDataPurger(access(false, List.of("tenant_billing_invoice_sequence"), null))
				.canPurge("acme")).isFalse();
	}

	@Test
	@DisplayName("purge delegates to erase")
	void purgeDelegatesToErase() {
		List<String> erased = new java.util.ArrayList<>();
		TenantTableDataAccess delegate = new TenantTableDataAccess() {
			@Override
			public List<TenantTableDescriptor> tables() {
				return List.of();
			}

			@Override
			public boolean canErase(String tenantId) {
				return true;
			}

			@Override
			public List<String> uncoveredTables(String tenantId) {
				return List.of();
			}

			@Override
			public int erase(String tenantId) {
				erased.add(tenantId);
				return 1;
			}

			@Override
			public Map<String, List<Map<String, Object>>> readDatasets(String tenantId) {
				return Map.of();
			}
		};

		new TenantTableDataPurger(delegate).purge("acme");

		assertThat(erased).containsExactly("acme");
	}

	@Test
	@DisplayName("a checked erasure failure is wrapped naming the tenant and the uncovered tables")
	void checkedErasureFailureNamesTenantAndUncoveredTables() {
		TenantTableDataPurger purger = new TenantTableDataPurger(
				access(true, List.of("tenant_billing_invoice_sequence", "tenant_lifecycle_event"),
						new java.sql.SQLException("deadlock")));

		assertThatThrownBy(() -> purger.purge("acme"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("acme")
				.hasMessageContaining("deadlock")
				.hasMessageContaining("tenant_billing_invoice_sequence")
				.hasMessageContaining("tenant_lifecycle_event")
				.hasCauseInstanceOf(java.sql.SQLException.class);
	}

	@Test
	@DisplayName("a runtime erasure failure propagates unchanged")
	void runtimeErasureFailurePropagates() {
		TenantTableDataPurger purger = new TenantTableDataPurger(
				access(true, List.of(), new IllegalStateException("boom")));

		assertThatThrownBy(() -> purger.purge("acme"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessage("boom");
	}

	@Test
	@DisplayName("uncoveredTables exposes the data access report for durable evidence")
	void uncoveredTablesDelegates() {
		TenantTableDataPurger purger = new TenantTableDataPurger(
				access(false, List.of("tenant_billing_invoice_sequence"), null));

		assertThat(purger.uncoveredTables("acme")).containsExactly("tenant_billing_invoice_sequence");
	}
}

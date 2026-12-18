package com.holonplatform.multitenant.onboarding.internal;

import com.holonplatform.multitenant.data.TenantDataSourceRegistry;
import com.holonplatform.multitenant.data.migration.TenantSchemaInitializer;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link DataModuleTenantSchemaCleanup}.
 *
 * <p>The bean is registered unconditionally by the onboarding auto-configuration, so its mere
 * presence must not be read as "a tenant schema can be dropped": deletion and offboarding use
 * {@link com.holonplatform.multitenant.lifecycle.TenantSchemaCleanup#canDropSchema()} to decide
 * whether an erasure participant exists, and this adapter has to answer honestly when it was
 * wired without a schema initializer.
 */
class DataModuleTenantSchemaCleanupTest {

	@Test
	void canDropSchema_isFalseWithoutASchemaInitializer() {
		DataModuleTenantSchemaCleanup cleanup =
				new DataModuleTenantSchemaCleanup(null, mock(TenantDataSourceRegistry.class));

		assertThat(cleanup.canDropSchema()).isFalse();
	}

	@Test
	void canDropSchema_isTrueWithASchemaInitializerThatCanDrop() {
		TenantSchemaInitializer initializer = mock(TenantSchemaInitializer.class);
		when(initializer.canDropSchema()).thenReturn(true);

		assertThat(new DataModuleTenantSchemaCleanup(initializer, null).canDropSchema()).isTrue();
	}

	@Test
	void canDropSchema_isFalseWhenTheInitializerOnlyEvictsThePool() {
		// DATABASE_PER_TENANT: the initializer drops nothing, so it must not count as an
		// erasure participant for deletion or offboarding.
		TenantSchemaInitializer initializer = mock(TenantSchemaInitializer.class);
		when(initializer.canDropSchema()).thenReturn(false);

		assertThat(new DataModuleTenantSchemaCleanup(initializer, mock(TenantDataSourceRegistry.class))
				.canDropSchema()).isFalse();
	}

	@Test
	void dropSchema_delegatesToTheInitializerAndEvictsThePool() {
		TenantSchemaInitializer initializer = mock(TenantSchemaInitializer.class);
		TenantDataSourceRegistry registry = mock(TenantDataSourceRegistry.class);

		new DataModuleTenantSchemaCleanup(initializer, registry).dropSchema("acme");

		verify(initializer).dropSchema("acme");
		verify(registry).evict("acme");
	}

	@Test
	void dropSchema_withoutAnInitializerOnlyWarns() {
		// Deliberate: a shared-schema deployment must not fail an offboarding step because there
		// is no schema to drop. The fail-closed decision happens earlier, through canDropSchema().
		DataModuleTenantSchemaCleanup cleanup = new DataModuleTenantSchemaCleanup(null, null);

		assertThatCode(() -> cleanup.dropSchema("acme")).doesNotThrowAnyException();
	}
}

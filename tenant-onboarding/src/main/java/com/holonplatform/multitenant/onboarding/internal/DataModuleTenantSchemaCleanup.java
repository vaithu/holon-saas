package com.holonplatform.multitenant.onboarding.internal;

import com.holonplatform.multitenant.data.TenantDataSourceRegistry;
import com.holonplatform.multitenant.data.migration.TenantSchemaInitializer;
import com.holonplatform.multitenant.lifecycle.TenantSchemaCleanup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;

/**
 * Adapts the {@code tenant-data} module's schema initializer and pool registry to the
 * {@link TenantSchemaCleanup} SPI consumed by the administration/offboarding module.
 *
 * <p>Lives in {@code tenant-onboarding} because that module already has the (optional)
 * {@code tenant-data} dependency and owns schema provisioning; this keeps {@code tenant-admin}
 * free of a compile-time dependency on {@code tenant-data}. Both delegates are nullable so a
 * shared-schema or test context still starts, with a loud warning when a schema drop was
 * requested but impossible.
 */
public class DataModuleTenantSchemaCleanup implements TenantSchemaCleanup {

	private static final Logger log = LoggerFactory.getLogger(DataModuleTenantSchemaCleanup.class);

	private final TenantSchemaInitializer schemaInitializer;
	private final TenantDataSourceRegistry registry;

	public DataModuleTenantSchemaCleanup(TenantSchemaInitializer schemaInitializer,
			TenantDataSourceRegistry registry) {
		this.schemaInitializer = schemaInitializer;
		this.registry = registry;
	}

	/**
	 * {@code false} when no {@link TenantSchemaInitializer} is available, or when the configured
	 * strategy leaves tenant databases to the application ({@code DATABASE_PER_TENANT}, where
	 * {@code dropSchema} only evicts the pool). This bean is registered unconditionally, so its
	 * presence alone must not be read as "a schema can be dropped" — deletion and offboarding
	 * would otherwise record a tenant as erased when nothing was.
	 */
	@Override
	public boolean canDropSchema() {
		return schemaInitializer != null && schemaInitializer.canDropSchema();
	}

	@Override
	public void dropSchema(String tenantId) {
		Objects.requireNonNull(tenantId, "tenantId must not be null");
		evictTenantPool(tenantId);
		if (schemaInitializer == null) {
			log.warn("No TenantSchemaInitializer bean available — schema for tenant '{}' was NOT dropped "
					+ "during offboarding (shared-schema deployment, or tenant-data not on classpath)",
					tenantId);
			return;
		}
		schemaInitializer.dropSchema(tenantId);
	}

	@Override
	public void evictTenantPool(String tenantId) {
		Objects.requireNonNull(tenantId, "tenantId must not be null");
		if (registry == null) {
			return;
		}
		try {
			registry.evict(tenantId);
		} catch (RuntimeException e) {
			log.error("Failed to evict tenant connection pool for '{}'", tenantId, e);
		}
	}
}

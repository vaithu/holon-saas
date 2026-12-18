package com.holonplatform.multitenant.data.migration;

import java.time.Instant;

/**
 * Immutable snapshot of what a {@link TenantSchemaInitializer} has done since it was created.
 *
 * <p>Counters are per instance and reset on restart: they describe this JVM's behaviour, not a
 * durable ledger. Tenant ids and the failure message are operational data, kept so an operator
 * looking at a health endpoint can see which tenant is broken without reading logs; no row data is
 * ever recorded here.
 *
 * @param migrated           tenant migrations that completed successfully
 * @param failed             tenant migrations that threw
 * @param skippedShared      calls that provisioned nothing because the strategy is {@code SHARED}
 * @param lastSuccessAt      when the most recent successful migration finished; {@code null} if none
 * @param lastSuccessTenantId the tenant of that migration; {@code null} if none
 * @param lastFailureAt      when the most recent failure happened; {@code null} if none
 * @param lastFailureTenantId the tenant of that failure; {@code null} if none
 * @param lastFailureMessage a short description of that failure; {@code null} if none
 */
public record TenantMigrationStatus(
		long migrated,
		long failed,
		long skippedShared,
		Instant lastSuccessAt,
		String lastSuccessTenantId,
		Instant lastFailureAt,
		String lastFailureTenantId,
		String lastFailureMessage) {

	/** A status describing an initializer that has not run a migration yet. */
	public static TenantMigrationStatus empty() {
		return new TenantMigrationStatus(0L, 0L, 0L, null, null, null, null, null);
	}

	/** Returns a copy with one more successful migration, recorded as the most recent success. */
	public TenantMigrationStatus withSuccess(String tenantId, Instant at) {
		return new TenantMigrationStatus(migrated + 1, failed, skippedShared, at, tenantId,
				lastFailureAt, lastFailureTenantId, lastFailureMessage);
	}

	/** Returns a copy with one more failure, recorded as the most recent failure. */
	public TenantMigrationStatus withFailure(String tenantId, String message, Instant at) {
		return new TenantMigrationStatus(migrated, failed + 1, skippedShared, lastSuccessAt,
				lastSuccessTenantId, at, tenantId, message);
	}

	/** Returns a copy with one more {@code SHARED} skip. */
	public TenantMigrationStatus withSkippedShared() {
		return new TenantMigrationStatus(migrated, failed, skippedShared + 1, lastSuccessAt,
				lastSuccessTenantId, lastFailureAt, lastFailureTenantId, lastFailureMessage);
	}
}

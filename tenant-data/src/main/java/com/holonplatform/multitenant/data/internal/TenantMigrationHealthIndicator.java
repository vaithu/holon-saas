package com.holonplatform.multitenant.data.internal;

import com.holonplatform.multitenant.data.migration.TenantMigrationStatus;
import com.holonplatform.multitenant.data.migration.TenantSchemaInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Actuator health indicator for tenant schema migration.
 *
 * <p>Reports how many tenant migrations succeeded, failed or were skipped because the strategy is
 * {@code SHARED}, together with the most recent success and failure.
 *
 * <p><strong>A failed tenant migration does not make the instance unhealthy.</strong> A migration
 * failure belongs to one tenant — its pool has already been evicted and that tenant is unusable —
 * while the instance keeps serving every other tenant. Reporting {@code DOWN} would take a healthy
 * instance out of rotation, and restarting does not fix a tenant's schema. The failure is therefore
 * surfaced as a detail (and in the logs) rather than as a status, so an operator sees it without a
 * load balancer acting on it. The indicator reports {@code DOWN} only when it cannot read the
 * migration state at all, which is an instance-level problem.
 */
public class TenantMigrationHealthIndicator implements HealthIndicator {

	private static final Logger log = LoggerFactory.getLogger(TenantMigrationHealthIndicator.class);

	private final TenantSchemaInitializer initializer;

	public TenantMigrationHealthIndicator(TenantSchemaInitializer initializer) {
		this.initializer = Objects.requireNonNull(initializer, "initializer must not be null");
	}

	@Override
	public Health health() {
		Map<String, Object> details = new LinkedHashMap<>();
		try {
			TenantMigrationStatus status = initializer.migrationStatus();
			if (status == null) {
				details.put("status", "not reported");
				return Health.up().withDetails(details).build();
			}
			details.put("migrated", status.migrated());
			details.put("failed", status.failed());
			details.put("skippedShared", status.skippedShared());
			if (status.lastSuccessTenantId() != null) {
				details.put("lastSuccessTenantId", status.lastSuccessTenantId());
				details.put("lastSuccessAt", String.valueOf(status.lastSuccessAt()));
			}
			if (status.lastFailureTenantId() != null) {
				details.put("lastFailureTenantId", status.lastFailureTenantId());
				details.put("lastFailureAt", String.valueOf(status.lastFailureAt()));
				details.put("lastFailureMessage", status.lastFailureMessage());
			}
			return Health.up().withDetails(details).build();
		} catch (Exception e) {
			log.debug("Tenant migration health probe failed: {}", e.getMessage());
			details.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
			return Health.down().withDetails(details).build();
		}
	}
}

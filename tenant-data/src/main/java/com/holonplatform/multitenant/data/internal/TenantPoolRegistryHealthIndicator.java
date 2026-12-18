package com.holonplatform.multitenant.data.internal;

import com.holonplatform.multitenant.data.TenantDataSourceRegistry;
import com.holonplatform.multitenant.data.TenantPoolRegistryStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Actuator health indicator for the per-tenant connection pool registry.
 *
 * <p>Reports how many pools are cached and open, how close the registry is to its bounds, and
 * whether the platform/bootstrap pool answers. That last part is the one that matters for
 * readiness: the primary {@code DataSource} is the tenant router, which fails closed without a
 * tenant context, so a generic DataSource health check says nothing about whether the platform
 * connection works.
 *
 * <p>The probe is side-effect free: it only validates a platform pool that already exists
 * ({@link TenantDataSourceRegistry#peekDataSource(String)}), because a health check must not open
 * pools for tenants — or for the platform — as a side effect of being polled.
 *
 * <p>A registry that cannot report its status, or a platform pool that refuses or fails
 * validation, is reported as {@code DOWN}. Pool counts and budget rejections are reported as
 * details and never change the status: a busy registry is not an unhealthy instance.
 */
public class TenantPoolRegistryHealthIndicator implements HealthIndicator {

	private static final Logger log = LoggerFactory.getLogger(TenantPoolRegistryHealthIndicator.class);

	/** Short enough not to stall a health endpoint that a load balancer polls every few seconds. */
	private static final int VALIDATION_TIMEOUT_SECONDS = 2;

	private final TenantDataSourceRegistry registry;

	public TenantPoolRegistryHealthIndicator(TenantDataSourceRegistry registry) {
		this.registry = Objects.requireNonNull(registry, "registry must not be null");
	}

	@Override
	public Health health() {
		Map<String, Object> details = new LinkedHashMap<>();
		try {
			TenantPoolRegistryStatus status = registry.status();
			if (status == null) {
				// An implementation that does not report a status is unknown, not broken.
				details.put("status", "not reported by " + registry.getClass().getSimpleName());
			} else {
				details.put("cachedPools", status.cachedPools());
				details.put("openPools", status.openPools());
				details.put("maxPools", status.maxPools());
				details.put("evictions", status.evictions());
				details.put("budgetEnforced", status.budgetEnforced());
				details.put("budgetRejections", status.budgetRejections());
				if (status.budgetEnforced()) {
					details.put("maxTotalConnections", status.maxTotalConnections());
					details.put("maxConnectionsPerPool", status.maxConnectionsPerPool());
					details.put("budgetPools", status.budgetPools());
				}
			}

			Optional<DataSource> platform = registry.peekDataSource(null);
			if (platform.isEmpty()) {
				details.put("platformPool", "not created yet");
				return Health.up().withDetails(details).build();
			}

			try (Connection connection = platform.get().getConnection()) {
				if (!connection.isValid(VALIDATION_TIMEOUT_SECONDS)) {
					details.put("platformPool", "connection did not validate");
					return Health.down().withDetails(details).build();
				}
			} catch (SQLException e) {
				log.debug("Platform pool health probe failed: {}", e.getMessage());
				details.put("platformPool", "unreachable");
				details.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
				return Health.down().withDetails(details).build();
			}

			details.put("platformPool", "reachable");
			return Health.up().withDetails(details).build();
		} catch (Exception e) {
			// An exception escaping a health indicator turns the whole endpoint into a 500 instead
			// of naming the one component that is broken.
			log.debug("Tenant pool registry health probe failed: {}", e.getMessage());
			details.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
			return Health.down().withDetails(details).build();
		}
	}
}

package com.holonplatform.multitenant.onboarding.internal;

import com.holonplatform.multitenant.data.TenantDataSourceRegistry;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Records {@link TenantLifecycleEvent}s into the per-tenant {@code tenant_lifecycle_event}
 * table created by {@code V1.4__tenant_lifecycle.sql}.
 *
 * <p>This is a best-effort local audit trail inside the tenant schema (useful for tenant-scoped
 * views and compliance exports while the schema still exists). It is deliberately not the
 * cross-tenant audit ledger — that remains the audit module's responsibility, fed by the same
 * Spring event. When the tenant schema does not exist yet (provisioning events) or has already
 * been dropped, the insert fails and is logged at DEBUG; a missing audit row must never break a
 * lifecycle transition.
 */
public class TenantLifecycleAuditRecorder {

	private static final Logger log = LoggerFactory.getLogger(TenantLifecycleAuditRecorder.class);

	private static final String INSERT_SQL = "INSERT INTO tenant_lifecycle_event "
			+ "(tenant_id, phase, previous_status, new_status, occurred_at, detail) "
			+ "VALUES (?, ?, ?, ?, ?, ?)";

	private final TenantDataSourceRegistry registry;

	public TenantLifecycleAuditRecorder(TenantDataSourceRegistry registry) {
		this.registry = registry;
	}

	@EventListener
	public void onLifecycleEvent(TenantLifecycleEvent event) {
		if (registry == null || event == null || event.getTenantId() == null) {
			return;
		}
		try {
			String detail = event.getDetails().isEmpty()
					? null
					: event.getDetails().entrySet().stream()
							.map(e -> e.getKey() + "=" + e.getValue())
							.collect(Collectors.joining("; "));
			try (Connection connection = registry.getDataSource(event.getTenantId()).getConnection();
					PreparedStatement statement = connection.prepareStatement(INSERT_SQL)) {
				statement.setString(1, event.getTenantId());
				statement.setString(2, event.getPhase().name());
				statement.setString(3, event.getPreviousStatus() == null ? null : event.getPreviousStatus().name());
				statement.setString(4, event.getNewStatus() == null ? null : event.getNewStatus().name());
				statement.setTimestamp(5, Timestamp.from(event.getOccurredAt()));
				statement.setString(6, detail);
				statement.executeUpdate();
			}
		} catch (Exception e) {
			log.debug("Could not record tenant lifecycle event {} for '{}' in tenant_lifecycle_event "
					+ "(tenant schema may not exist yet or may have been dropped): {}",
					event.getPhase(), event.getTenantId(), e.getMessage());
		}
	}
}

package com.holonplatform.multitenant.admin.internal;

import com.holonplatform.multitenant.admin.service.TenantDataPurger;
import com.holonplatform.multitenant.lifecycle.TenantTableDataAccess;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Objects;

/**
 * Bridges the row-level {@link TenantTableDataAccess} SPI to the offboarding/delete
 * {@link TenantDataPurger} participant contract.
 *
 * <p>Whether a registered bridge is a participant is decided by the data access itself:
 * {@link #canPurge(String)} delegates to {@link TenantTableDataAccess#canErase(String)}. A
 * data access that exists as a bean but cannot isolate every existing tenant table (for example
 * a schema-scoped table in a shared-schema deployment) must not be counted as an erasure
 * participant, otherwise offboarding would record the tenant as purged while rows remain.
 */
public class TenantTableDataPurger implements TenantDataPurger {

	private static final Logger log = LoggerFactory.getLogger(TenantTableDataPurger.class);

	private final TenantTableDataAccess access;

	public TenantTableDataPurger(TenantTableDataAccess access) {
		this.access = Objects.requireNonNull(access, "access must not be null");
	}

	@Override
	public boolean canPurge(String tenantId) {
		Objects.requireNonNull(tenantId, "tenantId must not be null");
		return access.canErase(tenantId);
	}

	@Override
	public void purge(String tenantId) {
		Objects.requireNonNull(tenantId, "tenantId must not be null");
		try {
			access.erase(tenantId);
		} catch (RuntimeException e) {
			throw e;
		} catch (Exception e) {
			throw failure(tenantId, e);
		}
	}

	/**
	 * The existing tables the data access cannot isolate for this tenant, for durable evidence.
	 * Mirrors {@link TenantTableDataAccess#uncoveredTables(String)}.
	 */
	public List<String> uncoveredTables(String tenantId) {
		Objects.requireNonNull(tenantId, "tenantId must not be null");
		List<String> uncovered = access.uncoveredTables(tenantId);
		return uncovered == null ? List.of() : List.copyOf(uncovered);
	}

	private IllegalStateException failure(String tenantId, Exception cause) {
		String uncoveredNote;
		try {
			List<String> uncovered = uncoveredTables(tenantId);
			uncoveredNote = uncovered.isEmpty()
					? " No uncovered tables were reported by the data access."
					: " Uncovered tables left untouched: " + uncovered + ".";
		} catch (RuntimeException probeFailure) {
			log.warn("Could not read uncovered tenant tables for '{}' while reporting an erasure failure",
					tenantId, probeFailure);
			uncoveredNote = " Uncovered tables could not be determined: " + probeFailure.getMessage();
		}
		String message = "Failed to erase tenant tables for tenant '" + tenantId + "'";
		if (cause.getMessage() != null && !cause.getMessage().isBlank()) {
			message += ": " + cause.getMessage();
		}
		return new IllegalStateException(message + "." + uncoveredNote, cause);
	}
}

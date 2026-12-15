package com.holonplatform.multitenant.lifecycle;

import com.holonplatform.multitenant.TenantDetails;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Optional;

/**
 * Attribute keys under which the tenant lifecycle record is persisted on
 * {@link TenantDetails#attributes()} (the platform {@code tenant_attributes} table) and the
 * shared, fail-closed parsers for those values.
 *
 * <h2>Why the tenant registry rather than a framework table</h2>
 * <p>The framework ships migration scripts only for tenant schemas; the platform schema is
 * application-owned (see the demo's platform migration and the fact that its tables are
 * already {@code tenant}, {@code tenant_features} and {@code tenant_attributes}). Lifecycle
 * state must survive the tenant schema being dropped and every application restart, so the
 * existing platform attribute map is the only durable store available without requiring
 * applications to add a plugin-specific platform table. Keeping the keys public and parsed here
 * also lets any module (billing, audit, onboarding) read the state without depending on the
 * administration module.
 *
 * <p>Corrupt values fail closed: parsing throws {@link IllegalStateException} rather than
 * silently treating a terminated tenant as active.
 */
public final class TenantLifecycleAttributes {

	/** Prefix reserved for lifecycle keys on the tenant's attribute map. */
	public static final String PREFIX = "_lifecycle.";

	public static final String STATE = PREFIX + "state";
	public static final String STAGE = PREFIX + "stage";
	public static final String DISPOSITION = PREFIX + "disposition";
	public static final String RETENTION = PREFIX + "retention";
	public static final String REASON = PREFIX + "reason";
	public static final String REQUESTED_AT = PREFIX + "requestedAt";
	public static final String SUSPENDED_AT = PREFIX + "suspendedAt";
	public static final String TERMINATED_AT = PREFIX + "terminatedAt";
	public static final String PURGE_AFTER = PREFIX + "purgeAfter";
	public static final String EXPORT_FORMAT = PREFIX + "exportFormat";
	public static final String EXPORT_PATH = PREFIX + "exportPath";
	public static final String TOMBSTONE = PREFIX + "tombstone";
	public static final String TOMBSTONED_AT = PREFIX + "tombstonedAt";
	public static final String FAILURE = PREFIX + "failure";

	/** Same key as {@code TenantOnboardingService.PROVISIONING_STARTED_AT_ATTRIBUTE}. */
	public static final String PROVISIONING_STARTED_AT = "_provisioningStartedAt";

	/** JSON array of provisioning history entries, owned by the onboarding module. */
	public static final String PROVISIONING_HISTORY = "_provisioning.history";

	private TenantLifecycleAttributes() {
	}

	/** Returns whether the tenant record is marked as a permanent tombstone. */
	public static boolean isTombstoned(TenantDetails tenant) {
		return tenant != null && "true".equalsIgnoreCase(tenant.attributes().get(TOMBSTONE));
	}

	/**
	 * Returns the persisted lifecycle state, or empty when no lifecycle workflow has been
	 * recorded for this tenant (which means the tenant is in {@link OffboardingState#ACTIVE}).
	 *
	 * @throws IllegalStateException when the stored value is not a valid state
	 */
	public static Optional<OffboardingState> stateOf(TenantDetails tenant) {
		return parseEnum(tenant, STATE, OffboardingState.class);
	}

	/** Returns the persisted stage, defaulting to {@link OffboardingStage#REQUESTED}. */
	public static OffboardingStage stageOf(TenantDetails tenant) {
		return parseEnum(tenant, STAGE, OffboardingStage.class).orElse(OffboardingStage.REQUESTED);
	}

	/** Returns the persisted disposition, defaulting to {@link DataDisposition#DELETE}. */
	public static DataDisposition dispositionOf(TenantDetails tenant) {
		return parseEnum(tenant, DISPOSITION, DataDisposition.class).orElse(DataDisposition.DELETE);
	}

	/** Returns the persisted export format, defaulting to {@link ExportFormat#JSONL}. */
	public static ExportFormat exportFormatOf(TenantDetails tenant) {
		return parseEnum(tenant, EXPORT_FORMAT, ExportFormat.class).orElse(ExportFormat.JSONL);
	}

	/** Returns the persisted retention duration, defaulting to {@link Duration#ZERO}. */
	public static Duration retentionOf(TenantDetails tenant) {
		String value = tenant.attributes().get(RETENTION);
		if (value == null || value.isBlank()) {
			return Duration.ZERO;
		}
		try {
			return Duration.parse(value.trim());
		} catch (DateTimeParseException e) {
			throw new IllegalStateException("Invalid retention duration '" + value + "' on tenant '"
					+ tenant.tenantId() + "'", e);
		}
	}

	/** Parses an instant attribute. */
	public static Optional<Instant> instantOf(TenantDetails tenant, String key) {
		String value = tenant.attributes().get(key);
		if (value == null || value.isBlank()) {
			return Optional.empty();
		}
		try {
			return Optional.of(Instant.parse(value.trim()));
		} catch (DateTimeParseException e) {
			throw new IllegalStateException("Invalid instant '" + value + "' in attribute '" + key
					+ "' on tenant '" + tenant.tenantId() + "'", e);
		}
	}

	/** Returns the stored reason, or {@code null}. */
	public static String reasonOf(TenantDetails tenant) {
		return tenant.attributes().get(REASON);
	}

	/** Returns the stored failure description, or {@code null}. */
	public static String failureOf(TenantDetails tenant) {
		return tenant.attributes().get(FAILURE);
	}

	/** Returns the stored export path, or {@code null}. */
	public static String exportPathOf(TenantDetails tenant) {
		return tenant.attributes().get(EXPORT_PATH);
	}

	/** Returns whether the tombstone flag is set. */
	public static boolean tombstonedOf(TenantDetails tenant) {
		return "true".equalsIgnoreCase(tenant.attributes().get(TOMBSTONE));
	}

	/** Formats an instant for storage; {@code null} stays {@code null}. */
	public static String formatInstant(Instant instant) {
		return instant == null ? null : instant.toString();
	}

	/** Formats a duration for storage; {@code null} stays {@code null}. */
	public static String formatDuration(Duration duration) {
		return duration == null ? null : duration.toString();
	}

	private static <E extends Enum<E>> Optional<E> parseEnum(TenantDetails tenant, String key, Class<E> type) {
		String value = tenant.attributes().get(key);
		if (value == null || value.isBlank()) {
			return Optional.empty();
		}
		try {
			return Optional.of(Enum.valueOf(type, value.trim().toUpperCase(java.util.Locale.ROOT)));
		} catch (IllegalArgumentException e) {
			throw new IllegalStateException("Invalid " + type.getSimpleName() + " value '" + value
					+ "' in attribute '" + key + "' on tenant '" + tenant.tenantId() + "'", e);
		}
	}
}

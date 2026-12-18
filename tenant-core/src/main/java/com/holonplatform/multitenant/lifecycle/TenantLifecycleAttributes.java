package com.holonplatform.multitenant.lifecycle;

import com.holonplatform.multitenant.TenantDetails;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

	/**
	 * Prefix of the numbered durable evidence keys ({@code _lifecycle.evidence.1} ...
	 * {@code _lifecycle.evidence.N}).
	 *
	 * <p>The per-tenant {@code tenant_lifecycle_event} table is dropped with the tenant schema,
	 * so what offboarding actually did is recorded on the platform tenant record instead. Each
	 * value is a compact {@code PHASE|timestamp|details} string and must never contain personal
	 * data (no termination reason, no tenant name/locale/attributes): the entry survives the
	 * tombstone scrub and stays readable after the tenant's own data is gone.
	 */
	public static final String EVIDENCE_PREFIX = PREFIX + "evidence.";

	/** Cap on retained evidence entries; the oldest entries are dropped first. */
	public static final int MAX_EVIDENCE_ENTRIES = 20;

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

	/**
	 * Returns the attribute key of the evidence entry at {@code index} ({@link #EVIDENCE_PREFIX}
	 * followed by a 1-based, bounded position).
	 *
	 * @throws IllegalArgumentException when {@code index} is less than 1
	 */
	public static String evidenceKey(int index) {
		if (index < 1) {
			throw new IllegalArgumentException("Evidence index must be >= 1");
		}
		return EVIDENCE_PREFIX + index;
	}

	/**
	 * Formats one evidence entry as {@code PHASE|timestamp|details}. Details are sanitised so a
	 * value can never break the three-field shape or inject line breaks; callers must pass only
	 * non-personal facts (phases, dispositions, counts, class and table names).
	 */
	public static String evidenceEntry(String phase, Instant at, String details) {
		if (phase == null || phase.isBlank()) {
			throw new IllegalArgumentException("Evidence phase must not be blank");
		}
		Instant timestamp = at != null ? at : Instant.now();
		return sanitizeEvidenceField(phase.trim()) + "|" + timestamp + "|" + sanitizeEvidenceField(details);
	}

	/**
	 * Returns the persisted evidence entries for a tenant, oldest first.
	 *
	 * <p>Malformed numbered keys are ignored rather than failing closed: unlike the lifecycle
	 * state, corrupt evidence must not make the tenant registry unreadable.
	 */
	public static List<String> evidenceOf(TenantDetails tenant) {
		if (tenant == null) {
			return List.of();
		}
		List<Map.Entry<Integer, String>> indexed = new ArrayList<>();
		tenant.attributes().forEach((key, value) -> {
			if (key == null || value == null || !key.startsWith(EVIDENCE_PREFIX)) {
				return;
			}
			String suffix = key.substring(EVIDENCE_PREFIX.length());
			try {
				int index = Integer.parseInt(suffix);
				if (index > 0) {
					indexed.add(Map.entry(index, value));
				}
			} catch (NumberFormatException ignored) {
				// Not a numbered evidence key; leave it untouched.
			}
		});
		if (indexed.isEmpty()) {
			return List.of();
		}
		indexed.sort(Comparator.comparingInt(entry -> entry.getKey()));
		return List.copyOf(indexed.stream().map(Map.Entry::getValue).toList());
	}

	/**
	 * Appends one evidence entry, keeping only the most recent {@link #MAX_EVIDENCE_ENTRIES}
	 * entries so the tenant record cannot grow without bound.
	 */
	public static List<String> appendEvidence(List<String> existing, String entry) {
		List<String> next = new ArrayList<>();
		if (existing != null) {
			for (String value : existing) {
				if (value != null && !value.isBlank()) {
					next.add(value);
				}
			}
		}
		if (entry != null && !entry.isBlank()) {
			next.add(entry);
		}
		if (next.size() > MAX_EVIDENCE_ENTRIES) {
			next = new ArrayList<>(next.subList(next.size() - MAX_EVIDENCE_ENTRIES, next.size()));
		}
		return List.copyOf(next);
	}

	/**
	 * Maps evidence entries to their numbered storage attributes ({@code _lifecycle.evidence.1..N}),
	 * preserving order.
	 */
	public static Map<String, String> evidenceAttributes(List<String> entries) {
		Map<String, String> attributes = new LinkedHashMap<>();
		if (entries != null) {
			int index = 1;
			for (String entry : entries) {
				if (entry != null && !entry.isBlank()) {
					attributes.put(evidenceKey(index++), entry);
				}
			}
		}
		return attributes;
	}

	private static String sanitizeEvidenceField(String value) {
		if (value == null) {
			return "";
		}
		String cleaned = value.replace('|', '/').replace('\r', ' ').replace('\n', ' ').trim();
		return cleaned;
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

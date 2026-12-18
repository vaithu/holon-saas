package com.holonplatform.multitenant.admin.internal;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.lifecycle.DataDisposition;
import com.holonplatform.multitenant.lifecycle.ExportFormat;
import com.holonplatform.multitenant.lifecycle.OffboardingStage;
import com.holonplatform.multitenant.lifecycle.OffboardingState;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleAttributes;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleSnapshot;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Persists the tenant lifecycle/offboarding record on the platform tenant entity.
 *
 * <p>The record lives in the tenant's {@code attributes} map ({@code tenant_attributes} table,
 * {@code _lifecycle.*} keys) — see {@link TenantLifecycleAttributes} for why the framework uses
 * the existing platform table instead of shipping a platform-schema migration. This class is the
 * only place that translates between that flat attribute map and the typed
 * {@link TenantLifecycleSnapshot}; all methods must be invoked from platform scope by the
 * caller (the service wraps every call in
 * {@link com.holonplatform.multitenant.TenantContext#callInPlatformScope(java.util.function.Supplier)}).
 *
 * <p>Only lifecycle keys are rewritten on save: application attributes and onboarding
 * provisioning attributes on the tenant record are preserved. Saving a scrubbed snapshot keeps
 * only the lifecycle keys and clears identifying fields, leaving a minimal tombstone record.
 */
public class TenantLifecycleStore {

	private final TenantDetailsDatastoreHelper datastoreHelper;

	public TenantLifecycleStore(TenantDetailsDatastoreHelper datastoreHelper) {
		this.datastoreHelper = Objects.requireNonNull(datastoreHelper, "datastoreHelper must not be null");
	}

	public Optional<TenantDetails> findTenant(String tenantId) {
		Objects.requireNonNull(tenantId, "tenantId must not be null");
		return datastoreHelper.findById(tenantId);
	}

	public TenantDetails requireTenant(String tenantId) {
		return findTenant(tenantId)
				.orElseThrow(() -> new IllegalArgumentException("Tenant not found: " + tenantId));
	}

	public List<TenantDetails> findAllTenants() {
		return datastoreHelper.findAll();
	}

	/** Returns the decoded lifecycle snapshot, or empty when no lifecycle record exists. */
	public Optional<TenantLifecycleSnapshot> findSnapshot(String tenantId) {
		return findTenant(tenantId).flatMap(this::decode);
	}

	/** Returns every tenant that has a recorded lifecycle state. */
	public List<TenantLifecycleSnapshot> findAllSnapshots() {
		return findAllTenants().stream()
				.map(this::decode)
				.flatMap(Optional::stream)
				.toList();
	}

	/**
	 * Persists the lifecycle record, preserving the tenant's other fields and attributes and any
	 * previously recorded evidence. Maps the offboarding state onto {@link TenantStatus} so the
	 * request path blocks the tenant as soon as the state becomes
	 * {@code SUSPENDING}/{@code TERMINATING}/{@code TERMINATED}.
	 */
	public TenantLifecycleSnapshot saveSnapshot(TenantLifecycleSnapshot snapshot) {
		return saveSnapshot(snapshot, null);
	}

	/**
	 * Persists the lifecycle record and appends {@code evidenceEntry} in the same datastore write,
	 * so a checkpoint can never be stored without its evidence (or evidence without its
	 * checkpoint). Callers must already be inside the platform-scope transaction — the same one
	 * that wraps the snapshot save — because both live on the one platform tenant record.
	 *
	 * @param snapshot      the lifecycle record to persist; never null
	 * @param evidenceEntry compact {@code PHASE|timestamp|details} entry, or {@code null} to
	 *                      preserve existing evidence only
	 */
	public TenantLifecycleSnapshot saveSnapshot(TenantLifecycleSnapshot snapshot, String evidenceEntry) {
		Objects.requireNonNull(snapshot, "snapshot must not be null");
		TenantDetails existing = requireTenant(snapshot.tenantId());
		datastoreHelper.save(toTenantDetails(existing, snapshot, false, evidenceEntry));
		return snapshot;
	}

	/**
	 * Persists the lifecycle record <em>and</em> reduces the platform tenant record to an
	 * anonymised tombstone: name/locale/timezone/theme cleared, features cleared, application
	 * attributes cleared. Used at the end of offboarding so re-creating the tenant id cannot
	 * inherit old metadata and the id remains reserved. Recorded evidence is preserved (and
	 * {@code evidenceEntry} appended in the same write), because it is the durable record of what
	 * offboarding did and contains no personal data.
	 */
	public TenantLifecycleSnapshot saveScrubbedSnapshot(TenantLifecycleSnapshot snapshot) {
		return saveScrubbedSnapshot(snapshot, null);
	}

	/**
	 * Scrubbed tombstone save that also appends one evidence entry in the same write.
	 *
	 * @param snapshot      the lifecycle record to persist; never null
	 * @param evidenceEntry compact {@code PHASE|timestamp|details} entry, or {@code null} to
	 *                      preserve existing evidence only
	 */
	public TenantLifecycleSnapshot saveScrubbedSnapshot(TenantLifecycleSnapshot snapshot, String evidenceEntry) {
		Objects.requireNonNull(snapshot, "snapshot must not be null");
		TenantDetails existing = requireTenant(snapshot.tenantId());
		datastoreHelper.save(toTenantDetails(existing, snapshot, true, evidenceEntry));
		return snapshot;
	}

	private Optional<TenantLifecycleSnapshot> decode(TenantDetails tenant) {
		Optional<OffboardingState> state = TenantLifecycleAttributes.stateOf(tenant);
		if (state.isEmpty()) {
			return Optional.empty();
		}
		return Optional.of(TenantLifecycleSnapshot.builder(tenant.tenantId(), state.get())
				.stage(TenantLifecycleAttributes.stageOf(tenant))
				.disposition(TenantLifecycleAttributes.dispositionOf(tenant))
				.retention(TenantLifecycleAttributes.retentionOf(tenant))
				.reason(TenantLifecycleAttributes.reasonOf(tenant))
				.requestedAt(TenantLifecycleAttributes.instantOf(tenant, TenantLifecycleAttributes.REQUESTED_AT).orElse(null))
				.suspendedAt(TenantLifecycleAttributes.instantOf(tenant, TenantLifecycleAttributes.SUSPENDED_AT).orElse(null))
				.terminatedAt(TenantLifecycleAttributes.instantOf(tenant, TenantLifecycleAttributes.TERMINATED_AT).orElse(null))
				.purgeAfter(TenantLifecycleAttributes.instantOf(tenant, TenantLifecycleAttributes.PURGE_AFTER).orElse(null))
				.exportFormat(TenantLifecycleAttributes.exportFormatOf(tenant))
				.exportPath(TenantLifecycleAttributes.exportPathOf(tenant))
				.tombstoned(TenantLifecycleAttributes.tombstonedOf(tenant))
				.tombstonedAt(TenantLifecycleAttributes.instantOf(tenant, TenantLifecycleAttributes.TOMBSTONED_AT).orElse(null))
				.failure(TenantLifecycleAttributes.failureOf(tenant))
				.build());
	}

	private static TenantDetails toTenantDetails(TenantDetails existing, TenantLifecycleSnapshot snapshot,
			boolean scrub, String evidenceEntry) {
		Map<String, String> attributes = new LinkedHashMap<>();
		if (!scrub) {
			existing.attributes().forEach((key, value) -> {
				if (key != null && value != null && !key.startsWith(TenantLifecycleAttributes.PREFIX)) {
					attributes.put(key, value);
				}
			});
		}
		// Evidence is the durable record of what offboarding did; the scrub clears identifying
		// metadata but must never erase it, otherwise the only evidence of the erasure disappears
		// with the tenant schema.
		List<String> evidence = TenantLifecycleAttributes.appendEvidence(
				TenantLifecycleAttributes.evidenceOf(existing), evidenceEntry);
		putLifecycleAttributes(attributes, snapshot, scrub, evidence);

		TenantDetails.Builder builder = TenantDetails.builder(existing.tenantId())
				.plan(existing.plan())
				.status(statusFor(snapshot.state()))
				.locale(scrub ? null : existing.locale())
				.timezone(scrub ? null : existing.timezone())
				.theme(scrub ? null : existing.theme())
				.attributes(attributes);
		if (!scrub) {
			builder.name(existing.name());
			builder.features(existing.features());
		}
		return builder.build();
	}

	private static void putLifecycleAttributes(Map<String, String> attributes,
			TenantLifecycleSnapshot snapshot, boolean scrub, List<String> evidence) {
		attributes.put(TenantLifecycleAttributes.STATE, snapshot.state().name());
		attributes.put(TenantLifecycleAttributes.STAGE, snapshot.stage().name());
		attributes.put(TenantLifecycleAttributes.DISPOSITION, snapshot.disposition().name());
		attributes.put(TenantLifecycleAttributes.RETENTION,
				TenantLifecycleAttributes.formatDuration(snapshot.retention()));
		attributes.put(TenantLifecycleAttributes.EXPORT_FORMAT, snapshot.exportFormat().name());
		if (!scrub && snapshot.reason() != null) {
			attributes.put(TenantLifecycleAttributes.REASON, snapshot.reason());
		}
		putInstant(attributes, TenantLifecycleAttributes.REQUESTED_AT, snapshot.requestedAt());
		putInstant(attributes, TenantLifecycleAttributes.SUSPENDED_AT, snapshot.suspendedAt());
		putInstant(attributes, TenantLifecycleAttributes.TERMINATED_AT, snapshot.terminatedAt());
		putInstant(attributes, TenantLifecycleAttributes.PURGE_AFTER, snapshot.purgeAfter());
		putInstant(attributes, TenantLifecycleAttributes.TOMBSTONED_AT, snapshot.tombstonedAt());
		if (snapshot.exportPath() != null) {
			attributes.put(TenantLifecycleAttributes.EXPORT_PATH, snapshot.exportPath());
		}
		if (snapshot.tombstoned()) {
			attributes.put(TenantLifecycleAttributes.TOMBSTONE, "true");
		}
		if (snapshot.failure() != null) {
			attributes.put(TenantLifecycleAttributes.FAILURE, snapshot.failure());
		}
		TenantLifecycleAttributes.evidenceAttributes(evidence).forEach(attributes::put);
	}

	private static void putInstant(Map<String, String> attributes, String key, Instant value) {
		if (value != null) {
			attributes.put(key, TenantLifecycleAttributes.formatInstant(value));
		}
	}

	private static TenantStatus statusFor(OffboardingState state) {
		return switch (state) {
			case ACTIVE -> TenantStatus.ACTIVE;
			case SUSPENDING, TERMINATING -> TenantStatus.SUSPENDED;
			case TERMINATED -> TenantStatus.DELETED;
		};
	}
}

package com.holonplatform.multitenant.admin.internal;

import com.holonplatform.multitenant.CachingTenantDetailsLoader;
import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.TenantIdentifiers;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.admin.lifecycle.TenantDataAnonymizer;
import com.holonplatform.multitenant.admin.lifecycle.TenantLifecycleProperties;
import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingException;
import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingReconciler;
import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingRequest;
import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingService;
import com.holonplatform.multitenant.admin.lifecycle.export.ExportResult;
import com.holonplatform.multitenant.admin.lifecycle.export.TenantDataExportContext;
import com.holonplatform.multitenant.admin.lifecycle.export.TenantDataExporter;
import com.holonplatform.multitenant.admin.service.TenantAdminAuthorizer;
import com.holonplatform.multitenant.admin.service.TenantDataPurger;
import com.holonplatform.multitenant.event.TenantStatusChangedEvent;
import com.holonplatform.multitenant.lifecycle.DataDisposition;
import com.holonplatform.multitenant.lifecycle.ExportFormat;
import com.holonplatform.multitenant.lifecycle.OffboardingStage;
import com.holonplatform.multitenant.lifecycle.OffboardingState;
import com.holonplatform.multitenant.lifecycle.TenantCacheInvalidationPublisher;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleAttributes;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleEvent;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleSnapshot;
import com.holonplatform.multitenant.lifecycle.TenantSchemaCleanup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Default {@link TenantOffboardingService} / {@link TenantOffboardingReconciler}.
 *
 * <h2>Crash safety and idempotency</h2>
 * <p>Every irreversible step is persisted before the next begins: the lifecycle record moves
 * through {@link OffboardingStage} checkpoints ({@code REQUESTED -> EXPORTED -> TERMINATED ->
 * DISPOSITION_APPLIED -> SCHEMA_DROPPED -> COMPLETED}). A crash between any two steps leaves a
 * record the reconciler continues from; the steps themselves are written to tolerate being run
 * twice (export overwrites its files, purgers/anonymisers are contractually idempotent, schema
 * drop is {@code IF EXISTS}, eviction and tombstoning are no-ops when already applied).
 *
 * <h2>Transaction, platform scope and cache invalidation</h2>
 * <p>The tenant registry lives in the platform schema. Every registry read/write runs inside
 * {@link TenantContext#callInPlatformScope(Supplier)}; the write transactions are started
 * programmatically <em>after</em> that scope is active (a transaction's connection is acquired
 * when it begins — see {@code DatabaseTenantAdminService}'s Javadoc for the same pitfall).
 * Cache invalidation, lifecycle events and status events are registered with
 * {@link TransactionSynchronizationManager} so they fire only after the transaction commits:
 * another instance or a concurrent request must never be told to reload state that then rolls
 * back.
 *
 * <h2>Tenant-scoped steps</h2>
 * <p>The export and anonymisation steps run with the tenant bound to {@link TenantContext}
 * (and <em>outside</em> platform scope) so tenant-aware data access reaches the tenant's own
 * schema. Purgers keep the existing {@link TenantDataPurger} convention of running in platform
 * scope, matching {@code DatabaseTenantAdminService#delete}.
 *
 * <h2>Fail-closed disposition</h2>
 * <p>A disposition step never records success without a participant. ANONYMISE requires at
 * least one {@link TenantDataAnonymizer} bean. DELETE requires at least one erasure participant:
 * a {@link TenantDataPurger} that reports {@link TenantDataPurger#canPurge(String)} for the
 * tenant, or a {@link TenantSchemaCleanup} bean that reports
 * {@link TenantSchemaCleanup#canDropSchema()} — dropping the tenant schema and evicting its pool
 * erases a schema-per-tenant deployment's data, but a cleanup wired for a shared-schema or
 * database-per-tenant deployment cannot and must not be counted. A registered purger that reports
 * {@code canPurge == false} is skipped with a warning and does not count: presence of a bean says
 * nothing about whether it can erase this tenant's data. When the required participant is
 * missing the step throws {@link TenantOffboardingException} naming the unsafe opt-out property
 * ({@code holon.tenant.lifecycle.anonymise-required=false} or
 * {@code holon.tenant.lifecycle.purge-required=false}); the failure is recorded on the lifecycle
 * snapshot and the stage is left for the next reconciliation retry.
 *
 * <h2>Durable evidence</h2>
 * <p>The per-tenant {@code tenant_lifecycle_event} table is dropped with the tenant schema, so
 * each checkpoint also appends a compact {@code PHASE|timestamp|details} entry to the platform
 * tenant record ({@code _lifecycle.evidence.N}, capped and free of personal data) in the same
 * transaction as the snapshot save; {@link #evidence(String)} returns them oldest-first.
 *
 * <h2>Fail-closed export</h2>
 * <p>The export step applies the same rule to exporters: a matching
 * {@link TenantDataExporter} only counts when it reports
 * {@link TenantDataExporter#exportsTenantData()}. The built-in JSONL/CSV exporters answer
 * {@code false} without a {@code TenantDataExportSource} bean, because they would write nothing
 * but the platform tenant registry row — recording such a run as {@code EXPORTED} would claim a
 * copy of the tenant's data that does not exist. With
 * {@code holon.tenant.lifecycle.export-required=true} (the default) the termination stays
 * {@code TERMINATING} for a retry; the opt-out skips the export and warns.
 */
public class DefaultTenantOffboardingService implements TenantOffboardingService, TenantOffboardingReconciler {

	private static final Logger log = LoggerFactory.getLogger(DefaultTenantOffboardingService.class);

	private final TenantLifecycleStore store;
	private final TenantAdminAuthorizer authorizer;
	private final ApplicationEventPublisher eventPublisher;
	private final List<TenantDataExporter> exporters;
	private final List<TenantDataPurger> purgers;
	private final List<TenantDataAnonymizer> anonymizers;
	private final TenantCacheInvalidationPublisher invalidationPublisher;
	/** {@code null} when the data module is absent (shared-schema / no schema drop possible). */
	private final TenantSchemaCleanup schemaCleanup;
	private final Optional<TenantDetailsLoader> tenantDetailsLoader;
	/** {@code null} when no transaction manager was supplied (unit tests): writes run unwrapped. */
	private final TransactionTemplate transactionTemplate;
	private final TenantLifecycleProperties properties;
	private final Clock clock;

	public DefaultTenantOffboardingService(TenantLifecycleStore store,
			TenantAdminAuthorizer authorizer,
			ApplicationEventPublisher eventPublisher,
			List<TenantDataExporter> exporters,
			List<TenantDataPurger> purgers,
			List<TenantDataAnonymizer> anonymizers,
			TenantCacheInvalidationPublisher invalidationPublisher,
			TenantSchemaCleanup schemaCleanup,
			Optional<TenantDetailsLoader> tenantDetailsLoader,
			PlatformTransactionManager transactionManager,
			TenantLifecycleProperties properties,
			Clock clock) {
		this.store = Objects.requireNonNull(store, "store must not be null");
		this.authorizer = Objects.requireNonNull(authorizer, "authorizer must not be null");
		this.eventPublisher = Objects.requireNonNull(eventPublisher, "eventPublisher must not be null");
		this.exporters = exporters == null ? List.of() : List.copyOf(exporters);
		this.purgers = purgers == null ? List.of() : List.copyOf(purgers);
		this.anonymizers = anonymizers == null ? List.of() : List.copyOf(anonymizers);
		this.invalidationPublisher = invalidationPublisher != null
				? invalidationPublisher
				: (tenantId, reason) -> { };
		this.schemaCleanup = schemaCleanup;
		this.tenantDetailsLoader = tenantDetailsLoader != null ? tenantDetailsLoader : Optional.empty();
		this.transactionTemplate = transactionManager != null ? new TransactionTemplate(transactionManager) : null;
		this.properties = Objects.requireNonNull(properties, "properties must not be null");
		this.clock = clock != null ? clock : Clock.systemUTC();
	}

	// -------------------------------------------------------------------------
	// TenantOffboardingService (operator API, authorized)
	// -------------------------------------------------------------------------

	@Override
	public TenantLifecycleSnapshot suspend(String tenantId, String reason) {
		Objects.requireNonNull(tenantId, "tenantId must not be null");
		validateTenantId(tenantId);
		authorizer.authorize("offboard.suspend");
		return inPlatformTransaction(() -> {
			TenantDetails tenant = store.requireTenant(tenantId);
			Optional<TenantLifecycleSnapshot> existingOpt = store.findSnapshot(tenantId);
			if (existingOpt.isPresent()) {
				OffboardingState state = existingOpt.get().state();
				if (state == OffboardingState.SUSPENDING) {
					return existingOpt.get();
				}
				if (state == OffboardingState.TERMINATING || state == OffboardingState.TERMINATED) {
					throw new IllegalStateException("Tenant '" + tenantId + "' is " + state
							+ " and cannot transition to SUSPENDING");
				}
			}
			OffboardingState current = existingOpt.map(TenantLifecycleSnapshot::state).orElse(OffboardingState.ACTIVE);
			current.transitionTo(OffboardingState.SUSPENDING);
			Instant now = clock.instant();
			TenantLifecycleSnapshot.Builder builder = existingOpt.map(TenantLifecycleSnapshot::toBuilder)
					.orElseGet(() -> TenantLifecycleSnapshot.builder(tenantId, OffboardingState.ACTIVE)
							.retention(properties.getDefaultRetention())
							.disposition(properties.getDefaultDisposition())
							.exportFormat(properties.getDefaultExportFormat()));
			TenantLifecycleSnapshot next = builder
					.state(OffboardingState.SUSPENDING)
					.stage(OffboardingStage.REQUESTED)
					.reason(reason)
					.requestedAt(existingOpt.map(TenantLifecycleSnapshot::requestedAt)
							.filter(Objects::nonNull).orElse(now))
					.suspendedAt(now)
					.failure(null)
					.build();
			TenantStatus previousStatus = tenant.status();
			TenantLifecycleSnapshot saved = store.saveSnapshot(next,
					evidenceEntry(TenantLifecycleEvent.Phase.SUSPENDING, now, "state=SUSPENDING"));
			afterCommit(() -> {
				invalidateCaches(tenantId, "offboard-suspending");
				publishLifecycleEvent(saved, previousStatus, TenantStatus.SUSPENDED,
						TenantLifecycleEvent.Phase.SUSPENDING, detail("reason", saved.reason()));
				notifyStatusChanged(tenantId, previousStatus, TenantStatus.SUSPENDED);
			});
			return saved;
		});
	}

	@Override
	public TenantLifecycleSnapshot terminate(TenantOffboardingRequest request) {
		Objects.requireNonNull(request, "request must not be null");
		validateTenantId(request.tenantId());
		authorizer.authorize("offboard.terminate");
		TenantLifecycleSnapshot snapshot = beginTermination(request);
		return advanceTermination(snapshot, () -> true);
	}

	@Override
	public TenantLifecycleSnapshot resume(String tenantId) {
		Objects.requireNonNull(tenantId, "tenantId must not be null");
		validateTenantId(tenantId);
		authorizer.authorize("offboard.resume");
		TenantLifecycleSnapshot snapshot = inPlatform(() -> store.findSnapshot(tenantId)
				.orElseThrow(() -> new IllegalArgumentException(
						"Tenant not found or has no lifecycle record: " + tenantId)));
		if (snapshot.state() == OffboardingState.TERMINATING) {
			return advanceTermination(snapshot, () -> true);
		}
		return snapshot;
	}

	@Override
	public Optional<TenantLifecycleSnapshot> status(String tenantId) {
		Objects.requireNonNull(tenantId, "tenantId must not be null");
		authorizer.authorize("offboard.status");
		return inPlatform(() -> store.findSnapshot(tenantId));
	}

	@Override
	public boolean isTombstoned(String tenantId) {
		Objects.requireNonNull(tenantId, "tenantId must not be null");
		authorizer.authorize("offboard.isTombstoned");
		return inPlatform(() -> store.findTenant(tenantId)
				.map(TenantLifecycleAttributes::isTombstoned)
				.orElse(false));
	}

	@Override
	public List<String> evidence(String tenantId) {
		Objects.requireNonNull(tenantId, "tenantId must not be null");
		authorizer.authorize("offboard.evidence");
		return inPlatform(() -> store.findTenant(tenantId)
				.map(TenantLifecycleAttributes::evidenceOf)
				.orElse(List.of()));
	}

	// -------------------------------------------------------------------------
	// TenantOffboardingReconciler (system progression, no authorization)
	// -------------------------------------------------------------------------

	@Override
	public int reconcile() {
		return reconcile(() -> true);
	}

	@Override
	public int reconcile(BooleanSupplier lockHeld) {
		BooleanSupplier lease = lockHeld != null ? lockHeld : () -> true;
		List<TenantLifecycleSnapshot> snapshots = inPlatform(store::findAllSnapshots);
		Instant now = clock.instant();
		int processed = 0;
		for (TenantLifecycleSnapshot snapshot : snapshots) {
			if (!lease.getAsBoolean()) {
				log.warn("Offboarding job lock lease was lost — stopping reconciliation with work remaining");
				break;
			}
			try {
				if (snapshot.state() == OffboardingState.TERMINATING) {
					advanceTermination(snapshot, lease);
					processed++;
				} else if (snapshot.state() == OffboardingState.TERMINATED
						&& !snapshot.stage().isAtLeast(OffboardingStage.COMPLETED)
						&& snapshot.purgeAfter() != null
						&& !now.isBefore(snapshot.purgeAfter())) {
					applyDisposition(snapshot, lease);
					processed++;
				}
			} catch (RuntimeException e) {
				log.error("Failed to reconcile tenant lifecycle for '{}' — leaving it for the next run",
						snapshot.tenantId(), e);
			}
		}
		return processed;
	}

	// -------------------------------------------------------------------------
	// State machine progression
	// -------------------------------------------------------------------------

	private TenantLifecycleSnapshot beginTermination(TenantOffboardingRequest request) {
		String tenantId = request.tenantId();
		return inPlatformTransaction(() -> {
			TenantDetails tenant = store.requireTenant(tenantId);
			Optional<TenantLifecycleSnapshot> existingOpt = store.findSnapshot(tenantId);
			if (existingOpt.isPresent()) {
				OffboardingState existingState = existingOpt.get().state();
				if (existingState == OffboardingState.TERMINATED
						|| existingState == OffboardingState.TERMINATING) {
					// Idempotent: already terminating/terminated; keep the recorded options.
					return existingOpt.get();
				}
			}
			OffboardingState current = existingOpt.map(TenantLifecycleSnapshot::state).orElse(OffboardingState.ACTIVE);
			current.transitionTo(OffboardingState.TERMINATING);
			Instant now = clock.instant();
			TenantLifecycleSnapshot.Builder builder = existingOpt.map(TenantLifecycleSnapshot::toBuilder)
					.orElseGet(() -> TenantLifecycleSnapshot.builder(tenantId, OffboardingState.ACTIVE)
							.retention(properties.getDefaultRetention())
							.disposition(properties.getDefaultDisposition())
							.exportFormat(properties.getDefaultExportFormat()));
			if (request.reason() != null) {
				builder.reason(request.reason());
			}
			if (request.retention() != null) {
				builder.retention(request.retention());
			}
			if (request.disposition() != null) {
				builder.disposition(request.disposition());
			}
			if (request.exportFormat() != null) {
				builder.exportFormat(request.exportFormat());
			}
			TenantLifecycleSnapshot next = builder
					.state(OffboardingState.TERMINATING)
					.stage(existingOpt.map(TenantLifecycleSnapshot::stage).orElse(OffboardingStage.REQUESTED))
					.requestedAt(existingOpt.map(TenantLifecycleSnapshot::requestedAt)
							.filter(Objects::nonNull).orElse(now))
					.suspendedAt(existingOpt.map(TenantLifecycleSnapshot::suspendedAt)
							.filter(Objects::nonNull).orElse(now))
					.failure(null)
					.build();
			TenantStatus previousStatus = tenant.status();
			TenantLifecycleSnapshot saved = store.saveSnapshot(next,
					evidenceEntry(TenantLifecycleEvent.Phase.TERMINATING, now,
							"disposition=" + next.disposition().name()
									+ ";exportFormat=" + next.exportFormat().name()));
			afterCommit(() -> {
				invalidateCaches(tenantId, "offboard-terminating");
				publishLifecycleEvent(saved, previousStatus, TenantStatus.SUSPENDED,
						TenantLifecycleEvent.Phase.TERMINATING, detail("reason", saved.reason()));
				notifyStatusChanged(tenantId, previousStatus, TenantStatus.SUSPENDED);
			});
			return saved;
		});
	}

	private TenantLifecycleSnapshot advanceTermination(TenantLifecycleSnapshot snapshot, BooleanSupplier lockHeld) {
		if (snapshot.state() == OffboardingState.TERMINATED) {
			return snapshot;
		}
		if (snapshot.state() != OffboardingState.TERMINATING) {
			throw new IllegalStateException("Cannot advance termination for tenant '" + snapshot.tenantId()
					+ "' in state " + snapshot.state());
		}
		String tenantId = snapshot.tenantId();
		TenantLifecycleSnapshot current = snapshot;

		if (!current.stage().isAtLeast(OffboardingStage.EXPORTED)) {
			if (!lockHeld.getAsBoolean()) {
				throw new TenantOffboardingException(tenantId,
						"Job lock lease lost before tenant data export — deferring termination");
			}
			TenantDetails tenant = inPlatform(() -> store.requireTenant(tenantId));
			// current is reassigned further down, so the lambda needs its own effectively-final copy.
			TenantLifecycleSnapshot exportTarget = current;
			List<TenantDataExporter> matching = exporters.stream()
					.filter(exporter -> exporter != null && exporter.format() == exportTarget.exportFormat())
					.toList();
			// A registered exporter is not the same as an export. The built-in JSONL/CSV exporters write
			// only the platform tenant registry row when no TenantDataExportSource bean exists, and a
			// custom exporter may do the same. Ask the capability — as the erasure participants are asked —
			// so a tenant is never recorded as EXPORTED while none of its own data was written and its
			// only copy is about to be erased.
			boolean exportsTenantData = matching.stream().anyMatch(TenantDataExporter::exportsTenantData);
			String exportPath = current.exportPath();
			if (matching.isEmpty()) {
				if (properties.isExportRequired()) {
					throw new TenantOffboardingException(tenantId,
							"No TenantDataExporter registered for format " + current.exportFormat()
									+ " and holon.tenant.lifecycle.export-required is true (fail closed). "
									+ "Register an exporter or explicitly opt out by setting "
									+ "holon.tenant.lifecycle.export-required=false.");
				}
				log.warn("No TenantDataExporter registered for format {} and export-required=false — "
						+ "terminating tenant '{}' without exporting its data", current.exportFormat(), tenantId);
			} else if (!exportsTenantData) {
				if (properties.isExportRequired()) {
					throw new TenantOffboardingException(tenantId,
							"No TenantDataExporter for format " + current.exportFormat()
									+ " exports tenant data: every registered exporter reports "
									+ "exportsTenantData() == false, so the export would contain only the "
									+ "platform tenant registry row, and holon.tenant.lifecycle.export-required "
									+ "is true (fail closed). Register a TenantDataExportSource bean (the built-in "
									+ "JSONL/CSV exporters export no tenant data without one) or an exporter that "
									+ "writes the tenant's data, or explicitly opt out by setting "
									+ "holon.tenant.lifecycle.export-required=false (unsafe: the tenant is "
									+ "terminated with no copy of its data).");
				}
				log.warn("Every TenantDataExporter for format {} reports exportsTenantData() == false "
						+ "and export-required=false — terminating tenant '{}' without exporting its data",
						current.exportFormat(), tenantId);
			} else {
				exportPath = runExport(tenant, current, matching);
			}
			TenantLifecycleSnapshot exported = current.toBuilder()
					.stage(OffboardingStage.EXPORTED)
					.exportPath(exportPath)
					.failure(null)
					.build();
			current = saveSnapshotInTransaction(exported,
					evidenceEntry(TenantLifecycleEvent.Phase.EXPORTED, clock.instant(),
							"format=" + exported.exportFormat().name()
									+ ";exportPathRecorded=" + (exported.exportPath() != null)),
					saved -> publishLifecycleEvent(saved,
							TenantStatus.SUSPENDED, TenantStatus.SUSPENDED,
							TenantLifecycleEvent.Phase.EXPORTED,
							detail("exportPath", saved.exportPath())));
		}

		if (!lockHeld.getAsBoolean()) {
			throw new TenantOffboardingException(tenantId,
					"Job lock lease lost before finalizing termination — deferring tombstone");
		}
		TenantDetails tenant = inPlatform(() -> store.requireTenant(tenantId));
		Instant now = clock.instant();
		TenantLifecycleSnapshot finalized = current.toBuilder()
				.state(current.state().transitionTo(OffboardingState.TERMINATED))
				.stage(OffboardingStage.TERMINATED)
				.terminatedAt(now)
				.tombstoned(true)
				.tombstonedAt(now)
				.purgeAfter(now.plus(current.retention()))
				.failure(null)
				.build();
		TenantStatus previousStatus = tenant.status();
		return saveSnapshotInTransaction(finalized,
				evidenceEntry(TenantLifecycleEvent.Phase.TERMINATED, now,
						"disposition=" + finalized.disposition().name()),
				saved -> {
					invalidateCaches(tenantId, "offboard-terminated");
					publishLifecycleEvent(saved, previousStatus, TenantStatus.DELETED,
							TenantLifecycleEvent.Phase.TERMINATED,
							detail("disposition", saved.disposition().name()));
					notifyStatusChanged(tenantId, previousStatus, TenantStatus.DELETED);
				});
	}

	private TenantLifecycleSnapshot applyDisposition(TenantLifecycleSnapshot snapshot, BooleanSupplier lockHeld) {
		String tenantId = snapshot.tenantId();
		TenantLifecycleSnapshot current = snapshot;
		try {
			if (!current.stage().isAtLeast(OffboardingStage.DISPOSITION_APPLIED)) {
				if (!lockHeld.getAsBoolean()) {
					throw new TenantOffboardingException(tenantId,
							"Job lock lease lost before data disposition — deferring");
				}
				if (current.disposition() == DataDisposition.DELETE) {
					PurgeSummary purge = runPurgers(tenantId);
					TenantLifecycleSnapshot applied = current.toBuilder()
							.stage(OffboardingStage.DISPOSITION_APPLIED)
							.failure(null)
							.build();
					String evidenceDetails = "participants=" + purge.participants()
							+ ";classes=" + joinOrNone(purge.participantClasses())
							+ ";uncovered=" + joinOrNone(purge.uncoveredTables());
					current = saveSnapshotInTransaction(applied,
							evidenceEntry(TenantLifecycleEvent.Phase.PURGED, clock.instant(), evidenceDetails),
							saved -> publishLifecycleEvent(saved,
									TenantStatus.DELETED, TenantStatus.DELETED,
									TenantLifecycleEvent.Phase.PURGED,
									detail("disposition", "DELETE")));
				} else {
					TenantDetails tenant = inPlatform(() -> store.requireTenant(tenantId));
					List<String> anonymiserClasses = runAnonymisers(tenantId, tenant);
					TenantLifecycleSnapshot applied = current.toBuilder()
							.stage(OffboardingStage.DISPOSITION_APPLIED)
							.failure(null)
							.build();
					String evidenceDetails = "participants=" + anonymiserClasses.size()
							+ ";classes=" + joinOrNone(anonymiserClasses);
					current = saveSnapshotInTransaction(applied,
							evidenceEntry(TenantLifecycleEvent.Phase.ANONYMISED, clock.instant(),
									evidenceDetails),
							saved -> publishLifecycleEvent(saved,
									TenantStatus.DELETED, TenantStatus.DELETED,
									TenantLifecycleEvent.Phase.ANONYMISED,
									detail("disposition", "ANONYMISE")));
				}
			}

			if (current.disposition() == DataDisposition.DELETE
					&& !current.stage().isAtLeast(OffboardingStage.SCHEMA_DROPPED)) {
				if (!lockHeld.getAsBoolean()) {
					throw new TenantOffboardingException(tenantId,
							"Job lock lease lost before schema drop — deferring");
				}
				boolean schemaDropped = dropSchemaAndEvictPool(tenantId);
				// The checkpoint advances either way so the workflow terminates; the lifecycle event
				// is published only when a schema was really dropped, so an audit trail never claims
				// an erasure that did not happen (a cleanup bean that cannot drop, or none at all).
				TenantLifecycleSnapshot dropped = current.toBuilder()
						.stage(OffboardingStage.SCHEMA_DROPPED)
						.failure(null)
						.build();
				current = saveSnapshotInTransaction(dropped,
						evidenceEntry(TenantLifecycleEvent.Phase.SCHEMA_DROPPED, clock.instant(),
								"schemaDropped=" + schemaDropped),
						saved -> {
							if (schemaDropped) {
								publishLifecycleEvent(saved, TenantStatus.DELETED, TenantStatus.DELETED,
										TenantLifecycleEvent.Phase.SCHEMA_DROPPED, Map.of());
							}
						});
			}

			// Clearing cached pools is required for both dispositions; deletion's schema drop
			// already evicted, but calling again is idempotent and covers a cleanup bean that
			// only dropped the schema.
			evictTenantPoolBestEffort(tenantId);

			TenantLifecycleSnapshot completed = current.toBuilder()
					.stage(OffboardingStage.COMPLETED)
					.tombstoned(true)
					.failure(null)
					.build();
			return saveScrubbedSnapshotInTransaction(completed,
					evidenceEntry(TenantLifecycleEvent.Phase.COMPLETED, clock.instant(),
							"disposition=" + completed.disposition().name()),
					saved -> {
						invalidateCaches(tenantId, "offboard-completed");
						publishLifecycleEvent(saved, TenantStatus.DELETED, TenantStatus.DELETED,
								TenantLifecycleEvent.Phase.COMPLETED,
								detail("disposition", saved.disposition().name()));
					});
		} catch (RuntimeException e) {
			recordFailure(current, e);
			throw e;
		}
	}

	// -------------------------------------------------------------------------
	// Steps
	// -------------------------------------------------------------------------

	private String runExport(TenantDetails tenant, TenantLifecycleSnapshot snapshot,
			List<TenantDataExporter> matching) {
		String tenantId = snapshot.tenantId();
		Path root;
		try {
			root = Path.of(properties.getExportDirectory()).toAbsolutePath().normalize();
		} catch (RuntimeException e) {
			throw new TenantOffboardingException(tenantId,
					"Invalid export directory '" + properties.getExportDirectory() + "'", e);
		}
		Path targetDirectory = root.resolve(tenantId).normalize();
		if (!targetDirectory.startsWith(root)) {
			throw new TenantOffboardingException(tenantId,
					"Refusing to export tenant '" + tenantId + "' outside the configured export directory");
		}
		try {
			Files.createDirectories(targetDirectory);
		} catch (IOException e) {
			throw new TenantOffboardingException(tenantId,
					"Could not create tenant export directory " + targetDirectory, e);
		}
		TenantDataExportContext context = new TenantDataExportContext(tenantId, tenant, targetDirectory,
				snapshot.exportFormat(),
				snapshot.requestedAt() != null ? snapshot.requestedAt() : clock.instant());
		long totalRows = 0;
		for (TenantDataExporter exporter : matching) {
			try {
				// Bind the tenant (without platform scope) so exporters can read tenant-scoped
				// tables through the tenant-aware DataSource.
				ExportResult result = TenantContextTemplate.call(tenant, () -> {
					try {
						return exporter.export(context);
					} catch (RuntimeException e) {
						throw e;
					} catch (Exception e) {
						throw new TenantOffboardingException(tenantId,
								"Tenant data export failed using " + exporter.getClass().getName(), e);
					}
				});
				if (result != null) {
					totalRows += result.rowCount();
					log.info("Exported {} row(s) for tenant '{}' to {} ({})",
							result.rowCount(), tenantId, result.outputPath(), result.format());
				}
			} catch (TenantOffboardingException e) {
				throw e;
			} catch (RuntimeException e) {
				throw new TenantOffboardingException(tenantId,
						"Tenant data export failed using " + exporter.getClass().getName(), e);
			}
		}
		log.info("Tenant '{}' data export completed ({} row(s)) in {}", tenantId, totalRows, targetDirectory);
		return targetDirectory.toString();
	}

	private PurgeSummary runPurgers(String tenantId) {
		List<TenantDataPurger> registered = purgers.stream().filter(Objects::nonNull).toList();
		List<TenantDataPurger> participants = new ArrayList<>();
		List<String> skipped = new ArrayList<>();
		for (TenantDataPurger purger : registered) {
			// A registered bean is not a participant that can erase this tenant's data: a bridge to
			// a data access that cannot isolate every existing tenant table (or a purger whose
			// backing store is absent for this tenant) must be skipped, not counted, or the step
			// would record PURGED while rows remain.
			boolean capable = TenantContext.callInPlatformScope(() -> purger.canPurge(tenantId));
			if (capable) {
				participants.add(purger);
			} else {
				skipped.add(purger.getClass().getName());
				log.warn("TenantDataPurger '{}' reports canPurge(tenantId) == false for tenant '{}' — "
						+ "skipping it as an erasure non-participant", purger.getClass().getName(), tenantId);
			}
		}
		if (participants.isEmpty() && !canDropSchema()) {
			// A TenantSchemaCleanup that can actually drop a schema counts as a participant: the
			// later SCHEMA_DROPPED stage drops the schema and evicts the pool, which erases a
			// schema-per-tenant deployment's data. A bean that reports canDropSchema() == false
			// (wired without its delegate, e.g. a shared-schema deployment) does not: with no
			// participant at all nothing can be erased.
			if (properties.isPurgeRequired()) {
				String message = "No TenantDataPurger bean and no TenantSchemaCleanup bean that can drop a schema "
						+ "for the DELETE disposition, and holon.tenant.lifecycle.purge-required is true "
						+ "(fail closed). Register a purger (or a schema cleanup for a schema-per-tenant "
						+ "deployment) or explicitly opt out by setting "
						+ "holon.tenant.lifecycle.purge-required=false (unsafe: tenant data is "
						+ "recorded as purged without being erased).";
				if (!skipped.isEmpty()) {
					message += " Skipped purger(s) that report canPurge(tenantId) == false for tenant '"
							+ tenantId + "': " + String.join(", ", skipped) + ".";
				}
				throw new TenantOffboardingException(tenantId, message);
			}
			log.warn("No TenantDataPurger or TenantSchemaCleanup registered for the DELETE disposition "
					+ "and purge-required=false — marking tenant '{}' as purged without erasing its data",
					tenantId);
		}
		List<Throwable> failures = new ArrayList<>();
		for (TenantDataPurger purger : participants) {
			try {
				TenantContext.runInPlatformScope(() -> purger.purge(tenantId));
			} catch (RuntimeException e) {
				failures.add(e);
				log.error("TenantDataPurger '{}' failed to purge data for tenant '{}'",
						purger.getClass().getName(), tenantId, e);
			}
		}
		if (!failures.isEmpty()) {
			TenantOffboardingException failure = new TenantOffboardingException(tenantId,
					"Tenant data purge failed for " + failures.size() + " purger(s)", failures.get(0));
			for (int i = 1; i < failures.size(); i++) {
				failure.addSuppressed(failures.get(i));
			}
			throw failure;
		}
		List<String> classes = participants.stream().map(purger -> purger.getClass().getName()).toList();
		return new PurgeSummary(participants.size(), classes, uncoveredTablesFor(tenantId, participants));
	}

	/**
	 * Reports the tables a bridge participant's data access left untouched, for durable evidence.
	 * Best effort: evidence must never fail an otherwise successful purge.
	 */
	private List<String> uncoveredTablesFor(String tenantId, List<TenantDataPurger> participants) {
		try {
			return TenantContext.callInPlatformScope(() -> {
				Set<String> uncovered = new LinkedHashSet<>();
				for (TenantDataPurger purger : participants) {
					if (purger instanceof TenantTableDataPurger bridge) {
						try {
							uncovered.addAll(bridge.uncoveredTables(tenantId));
						} catch (RuntimeException e) {
							log.warn("Could not read uncovered tenant tables from '{}' for evidence on "
									+ "tenant '{}'", purger.getClass().getName(), tenantId, e);
						}
					}
				}
				return List.copyOf(uncovered);
			});
		} catch (RuntimeException e) {
			log.warn("Could not collect uncovered tenant tables for evidence on tenant '{}'", tenantId, e);
			return List.of();
		}
	}

	private List<String> runAnonymisers(String tenantId, TenantDetails tenant) {
		List<TenantDataAnonymizer> participants = anonymizers.stream().filter(Objects::nonNull).toList();
		if (participants.isEmpty()) {
			// The schema is kept for ANONYMISE (see DataDisposition), so TenantSchemaCleanup is not
			// a participant here: only an anonymiser can scrub identifying data.
			if (properties.isAnonymiseRequired()) {
				throw new TenantOffboardingException(tenantId,
						"No TenantDataAnonymizer registered for the ANONYMISE disposition and "
								+ "holon.tenant.lifecycle.anonymise-required is true (fail closed). "
								+ "Register an anonymiser or explicitly opt out by setting "
								+ "holon.tenant.lifecycle.anonymise-required=false (unsafe: tenant data "
								+ "is recorded as anonymised without being anonymised).");
			}
			log.warn("No TenantDataAnonymizer registered for the ANONYMISE disposition and "
					+ "anonymise-required=false — marking tenant '{}' as anonymised without anonymising "
					+ "its data", tenantId);
		}
		List<Throwable> failures = new ArrayList<>();
		for (TenantDataAnonymizer anonymizer : participants) {
			try {
				TenantContextTemplate.run(tenant, () -> anonymizer.anonymise(tenantId));
			} catch (RuntimeException e) {
				failures.add(e);
				log.error("TenantDataAnonymizer '{}' failed to anonymise tenant '{}'",
						anonymizer.getClass().getName(), tenantId, e);
			}
		}
		if (!failures.isEmpty()) {
			TenantOffboardingException failure = new TenantOffboardingException(tenantId,
					"Tenant data anonymisation failed for " + failures.size() + " anonymiser(s)", failures.get(0));
			for (int i = 1; i < failures.size(); i++) {
				failure.addSuppressed(failures.get(i));
			}
			throw failure;
		}
		return participants.stream().map(anonymizer -> anonymizer.getClass().getName()).toList();
	}

	/**
	 * Whether a registered schema cleanup can actually erase a tenant's schema. A bean wired
	 * without its delegate reports {@code false} and must not count as an erasure participant.
	 */
	private boolean canDropSchema() {
		return schemaCleanup != null && schemaCleanup.canDropSchema();
	}

	/**
	 * Drops the tenant schema when a cleanup bean can do it.
	 *
	 * @return {@code true} when a schema was actually dropped, {@code false} when no cleanup bean
	 *         exists or it reports that it cannot drop one
	 */
	private boolean dropSchemaAndEvictPool(String tenantId) {
		if (schemaCleanup == null) {
			log.warn("No TenantSchemaCleanup bean available — schema for tenant '{}' was NOT dropped "
					+ "during offboarding (shared-schema deployment, or tenant-data/onboarding not on classpath)",
					tenantId);
			return false;
		}
		if (!schemaCleanup.canDropSchema()) {
			log.warn("TenantSchemaCleanup '{}' reports that it cannot drop a schema — schema for tenant "
					+ "'{}' was NOT dropped during offboarding", schemaCleanup.getClass().getName(), tenantId);
			return false;
		}
		try {
			TenantContext.runInPlatformScope(() -> schemaCleanup.dropSchema(tenantId));
			return true;
		} catch (RuntimeException e) {
			throw new TenantOffboardingException(tenantId,
					"Failed to drop tenant schema for '" + tenantId + "'", e);
		}
	}

	private void evictTenantPoolBestEffort(String tenantId) {
		if (schemaCleanup == null) {
			return;
		}
		try {
			TenantContext.runInPlatformScope(() -> schemaCleanup.evictTenantPool(tenantId));
		} catch (RuntimeException e) {
			log.error("Failed to evict connection pool for tenant '{}'", tenantId, e);
		}
	}

	// -------------------------------------------------------------------------
	// Persistence / notification helpers
	// -------------------------------------------------------------------------

	private TenantLifecycleSnapshot saveSnapshotInTransaction(TenantLifecycleSnapshot snapshot,
			Consumer<TenantLifecycleSnapshot> afterCommitAction) {
		return saveSnapshotInTransaction(snapshot, null, afterCommitAction);
	}

	/**
	 * Saves the snapshot and its evidence entry in one platform-scope transaction: a checkpoint
	 * (and its stage) must never be recorded without the evidence of what happened.
	 */
	private TenantLifecycleSnapshot saveSnapshotInTransaction(TenantLifecycleSnapshot snapshot,
			String evidenceEntry, Consumer<TenantLifecycleSnapshot> afterCommitAction) {
		return inPlatformTransaction(() -> {
			TenantLifecycleSnapshot saved = store.saveSnapshot(snapshot, evidenceEntry);
			if (afterCommitAction != null) {
				afterCommit(() -> afterCommitAction.accept(saved));
			}
			return saved;
		});
	}

	private TenantLifecycleSnapshot saveScrubbedSnapshotInTransaction(TenantLifecycleSnapshot snapshot,
			String evidenceEntry, Consumer<TenantLifecycleSnapshot> afterCommitAction) {
		return inPlatformTransaction(() -> {
			TenantLifecycleSnapshot saved = store.saveScrubbedSnapshot(snapshot, evidenceEntry);
			if (afterCommitAction != null) {
				afterCommit(() -> afterCommitAction.accept(saved));
			}
			return saved;
		});
	}

	private void recordFailure(TenantLifecycleSnapshot snapshot, RuntimeException error) {
		try {
			String message = error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName();
			TenantLifecycleSnapshot failed = snapshot.toBuilder().failure(message).build();
			saveSnapshotInTransaction(failed, null);
		} catch (RuntimeException saveEx) {
			log.error("Could not record offboarding failure on tenant '{}'", snapshot.tenantId(), saveEx);
		}
	}

	private void invalidateCaches(String tenantId, String reason) {
		tenantDetailsLoader.filter(CachingTenantDetailsLoader.class::isInstance)
				.map(CachingTenantDetailsLoader.class::cast)
				.ifPresent(cache -> cache.invalidate(tenantId));
		try {
			invalidationPublisher.publishInvalidation(tenantId, reason);
		} catch (RuntimeException e) {
			log.error("Failed to publish tenant cache invalidation for '{}' ({})", tenantId, reason, e);
		}
	}

	private void publishLifecycleEvent(TenantLifecycleSnapshot snapshot, TenantStatus previousStatus,
			TenantStatus newStatus, TenantLifecycleEvent.Phase phase, Map<String, String> details) {
		try {
			eventPublisher.publishEvent(new TenantLifecycleEvent(this, snapshot.tenantId(), phase,
					previousStatus, newStatus, details, clock.instant()));
		} catch (RuntimeException e) {
			log.error("Failed to publish TenantLifecycleEvent ({}) for tenant '{}'",
					phase, snapshot.tenantId(), e);
		}
	}

	private void notifyStatusChanged(String tenantId, TenantStatus previous, TenantStatus next) {
		if (previous == next) {
			return;
		}
		try {
			eventPublisher.publishEvent(new TenantStatusChangedEvent(this, tenantId, previous, next));
		} catch (RuntimeException e) {
			log.error("Failed to publish TenantStatusChangedEvent for tenant '{}' ({} -> {})",
					tenantId, previous, next, e);
		}
	}

	private static Map<String, String> detail(String key, String value) {
		return value == null ? Map.of() : Map.of(key, value);
	}

	/**
	 * Builds a durable evidence entry. Details must never carry personal data (no reason, no
	 * tenant name/locale/attributes) — the entry survives the tombstone scrub.
	 */
	private static String evidenceEntry(TenantLifecycleEvent.Phase phase, Instant at, String details) {
		return TenantLifecycleAttributes.evidenceEntry(phase.name(), at, details);
	}

	private static String joinOrNone(List<String> values) {
		return values == null || values.isEmpty() ? "none" : String.join(",", values);
	}

	private static void validateTenantId(String tenantId) {
		if (!TenantIdentifiers.isValid(tenantId)) {
			throw new IllegalArgumentException("Invalid tenant identifier '" + tenantId + "' — must be "
					+ TenantIdentifiers.RULE_DESCRIPTION);
		}
	}

	private <T> T inPlatform(Supplier<T> action) {
		return TenantContext.callInPlatformScope(action);
	}

	/**
	 * Runs {@code action} in platform scope, in a transaction that begins after the scope is
	 * active. Without a transaction manager the action runs unwrapped (unit tests).
	 */
	private <T> T inPlatformTransaction(Supplier<T> action) {
		return TenantContext.callInPlatformScope(() -> transactionTemplate != null
				? transactionTemplate.execute(status -> action.get())
				: action.get());
	}

	/**
	 * Runs {@code action} after the surrounding transaction commits, or immediately when no
	 * transaction synchronization is active.
	 */
	private static void afterCommit(Runnable action) {
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void afterCommit() {
					action.run();
				}
			});
		} else {
			action.run();
		}
	}

	/** What a successful purge step did, recorded as durable evidence on the tenant record. */
	private record PurgeSummary(int participants, List<String> participantClasses,
			List<String> uncoveredTables) {
	}
}

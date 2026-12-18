package com.holonplatform.multitenant.admin;

import com.holonplatform.multitenant.CachingTenantDetailsLoader;
import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantFeature;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.admin.internal.DefaultTenantOffboardingService;
import com.holonplatform.multitenant.admin.internal.TenantDetailsDatastoreHelper;
import com.holonplatform.multitenant.admin.internal.TenantLifecycleStore;
import com.holonplatform.multitenant.admin.internal.TenantTableDataPurger;
import com.holonplatform.multitenant.admin.lifecycle.TenantDataAnonymizer;
import com.holonplatform.multitenant.admin.lifecycle.TenantLifecycleProperties;
import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingException;
import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingRequest;
import com.holonplatform.multitenant.admin.lifecycle.export.ExportResult;
import com.holonplatform.multitenant.admin.lifecycle.export.JsonlTenantDataExporter;
import com.holonplatform.multitenant.admin.lifecycle.export.TenantDataExportContext;
import com.holonplatform.multitenant.admin.lifecycle.export.TenantDataExporter;
import com.holonplatform.multitenant.admin.lifecycle.export.TenantDataExportSource;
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
import com.holonplatform.multitenant.lifecycle.TenantTableDataAccess;
import com.holonplatform.multitenant.lifecycle.TenantTableDescriptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class DefaultTenantOffboardingServiceTest {

	@TempDir
	Path tempDir;

	private Map<String, TenantDetails> tenantStore;
	private TenantLifecycleStore lifecycleStore;
	private List<Object> events;
	private List<String> invalidations;
	private CachingTenantDetailsLoader cache;
	private MutableClock clock;
	private TenantLifecycleProperties properties;
	private TenantSchemaCleanup schemaCleanup;
	private AtomicBoolean authorized;
	private TenantAdminAuthorizer authorizer;

	@BeforeEach
	void setUp() {
		tenantStore = new ConcurrentHashMap<>();
		tenantStore.put("acme", TenantDetails.builder("acme")
				.name("Acme Corporation")
				.plan(TenantPlan.PROFESSIONAL)
				.status(TenantStatus.ACTIVE)
				.locale("en-AU")
				.timezone("Australia/Sydney")
				.theme("dark")
				.feature(TenantFeature.API_ACCESS.key())
				.attribute("appKey", "keep-me")
				.build());
		TenantDetailsDatastoreHelper helper = mock(TenantDetailsDatastoreHelper.class);
		when(helper.save(any(TenantDetails.class))).thenAnswer(inv -> {
			TenantDetails tenant = inv.getArgument(0);
			tenantStore.put(tenant.tenantId(), tenant);
			return tenant;
		});
		when(helper.findById(anyString())).thenAnswer(inv ->
				Optional.ofNullable(tenantStore.get((String) inv.getArgument(0))));
		when(helper.findAll()).thenAnswer(inv -> new ArrayList<>(tenantStore.values()));
		lifecycleStore = new TenantLifecycleStore(helper);

		events = new ArrayList<>();
		invalidations = new ArrayList<>();
		cache = mock(CachingTenantDetailsLoader.class);
		clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
		properties = new TenantLifecycleProperties();
		properties.setExportDirectory(tempDir.toString());
		properties.setDefaultRetention(Duration.ofDays(1));
		schemaCleanup = mock(TenantSchemaCleanup.class);
		// Mockito answers false for unstubbed default methods, so state the capability explicitly:
		// the shared mock represents a cleanup that really can drop a schema.
		when(schemaCleanup.canDropSchema()).thenReturn(true);
		authorized = new AtomicBoolean(true);
		authorizer = operation -> {
			if (!authorized.get()) {
				throw new SecurityException("denied: " + operation);
			}
		};
	}

	@AfterEach
	void tearDown() {
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.clearSynchronization();
		}
		TenantContext.clear();
	}

	private DefaultTenantOffboardingService service(List<TenantDataExporter> exporters,
			List<TenantDataPurger> purgers,
			List<TenantDataAnonymizer> anonymizers,
			TenantLifecycleProperties props) {
		return service(exporters, purgers, anonymizers, props, schemaCleanup);
	}

	private DefaultTenantOffboardingService service(List<TenantDataExporter> exporters,
			List<TenantDataPurger> purgers,
			List<TenantDataAnonymizer> anonymizers,
			TenantLifecycleProperties props,
			TenantSchemaCleanup cleanup) {
		ApplicationEventPublisher publisher = event -> events.add(event);
		TenantCacheInvalidationPublisher invalidationPublisher =
				(tenantId, reason) -> invalidations.add(tenantId + ":" + reason);
		return new DefaultTenantOffboardingService(lifecycleStore, authorizer, publisher, exporters, purgers,
				anonymizers, invalidationPublisher, cleanup, Optional.of(cache), null, props, clock);
	}

	private DefaultTenantOffboardingService service(List<TenantDataExporter> exporters,
			List<TenantDataPurger> purgers,
			List<TenantDataAnonymizer> anonymizers) {
		return service(exporters, purgers, anonymizers, properties);
	}

	/**
	 * A JSONL exporter backed by one source, so it reports that it exports tenant data. The
	 * built-in exporters without sources write only the platform tenant registry row and are
	 * now refused by the fail-closed export step.
	 */
	private static TenantDataExporter exporterWithSource() {
		return new JsonlTenantDataExporter(List.of(new TenantDataExportSource() {
			@Override
			public String datasetName() {
				return "demo_rows";
			}

			@Override
			public List<Map<String, Object>> rows(TenantDataExportContext context) {
				return List.of(Map.of("id", 1));
			}
		}));
	}

	private static <T> List<T> eventsOf(List<Object> events, Class<T> type) {
		return events.stream().filter(type::isInstance).map(type::cast).toList();
	}

	// ── Suspension ────────────────────────────────────────────────────────────

	@Test
	@DisplayName("suspend enters SUSPENDING, blocks access and publishes/evicts only after commit")
	void suspendAfterCommit() {
		TransactionSynchronizationManager.initSynchronization();
		DefaultTenantOffboardingService service = service(List.of(), List.of(), List.of());

		TenantLifecycleSnapshot snapshot = service.suspend("acme", "requested by customer");

		assertThat(snapshot.state()).isEqualTo(OffboardingState.SUSPENDING);
		assertThat(snapshot.reason()).isEqualTo("requested by customer");
		assertThat(snapshot.suspendedAt()).isEqualTo(clock.instant());
		assertThat(tenantStore.get("acme").status()).isEqualTo(TenantStatus.SUSPENDED);
		// This is what blocks the request path: TenantContextFilter denies any tenant whose
		// status is not ACTIVE, so the persisted status is the enforcement point.
		assertThat(tenantStore.get("acme").isActive()).isFalse();
		assertThat(tenantStore.get("acme").attributes())
				.containsEntry(TenantLifecycleAttributes.STATE, "SUSPENDING");

		assertThat(events).isEmpty();
		assertThat(invalidations).isEmpty();
		verify(cache, never()).invalidate(anyString());

		TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

		assertThat(eventsOf(events, TenantLifecycleEvent.class)).singleElement()
				.satisfies(event -> {
					assertThat(event.getPhase()).isEqualTo(TenantLifecycleEvent.Phase.SUSPENDING);
					assertThat(event.getNewStatus()).isEqualTo(TenantStatus.SUSPENDED);
				});
		assertThat(eventsOf(events, TenantStatusChangedEvent.class)).singleElement()
				.satisfies(event -> {
					assertThat(event.getPreviousStatus()).isEqualTo(TenantStatus.ACTIVE);
					assertThat(event.getNewStatus()).isEqualTo(TenantStatus.SUSPENDED);
				});
		verify(cache).invalidate("acme");
		assertThat(invalidations).containsExactly("acme:offboard-suspending");
	}

	@Test
	@DisplayName("suspend is idempotent while already SUSPENDING")
	void suspendIsIdempotent() {
		DefaultTenantOffboardingService service = service(List.of(), List.of(), List.of());

		TenantLifecycleSnapshot first = service.suspend("acme", "first");
		TenantLifecycleSnapshot second = service.suspend("acme", "second");

		assertThat(second.state()).isEqualTo(OffboardingState.SUSPENDING);
		assertThat(second.reason()).isEqualTo("first");
		assertThat(invalidations).containsExactly("acme:offboard-suspending");
		assertThat(eventsOf(events, TenantLifecycleEvent.class)).hasSize(1);
	}

	@Test
	@DisplayName("suspend refuses a tenant already TERMINATING or TERMINATED")
	void suspendRefusesTerminalStates() {
		DefaultTenantOffboardingService service = service(List.of(), List.of(), List.of());
		lifecycleStore.saveSnapshot(TenantLifecycleSnapshot.builder("acme", OffboardingState.TERMINATING)
				.requestedAt(clock.instant())
				.build());

		assertThatThrownBy(() -> service.suspend("acme", "too late"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("TERMINATING");

		lifecycleStore.saveSnapshot(TenantLifecycleSnapshot.builder("acme", OffboardingState.TERMINATED)
				.tombstoned(true)
				.build());
		assertThatThrownBy(() -> service.suspend("acme", "too late"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("TERMINATED");
	}

	@Test
	@DisplayName("every operator method is denied when the authorizer rejects")
	void authorizerAppliedToEveryMethod() {
		authorized.set(false);
		DefaultTenantOffboardingService service = service(List.of(), List.of(), List.of());

		assertThatThrownBy(() -> service.suspend("acme", "x")).isInstanceOf(SecurityException.class);
		assertThatThrownBy(() -> service.terminate(TenantOffboardingRequest.builder("acme").build()))
				.isInstanceOf(SecurityException.class);
		assertThatThrownBy(() -> service.resume("acme")).isInstanceOf(SecurityException.class);
		assertThatThrownBy(() -> service.status("acme")).isInstanceOf(SecurityException.class);
		assertThatThrownBy(() -> service.isTombstoned("acme")).isInstanceOf(SecurityException.class);
		assertThatThrownBy(() -> service.evidence("acme")).isInstanceOf(SecurityException.class);
	}

	// ── Termination + export ──────────────────────────────────────────────────

	@Test
	@DisplayName("terminate exports tenant data, tombstones the id and records the retention deadline")
	void terminateExportsAndTombstones() throws Exception {
		DefaultTenantOffboardingService service = service(
				List.of(exporterWithSource()), List.of(), List.of());

		TenantLifecycleSnapshot snapshot = service.terminate(
				TenantOffboardingRequest.builder("acme").reason("contract ended").build());

		assertThat(snapshot.state()).isEqualTo(OffboardingState.TERMINATED);
		assertThat(snapshot.stage()).isEqualTo(OffboardingStage.TERMINATED);
		assertThat(snapshot.tombstoned()).isTrue();
		assertThat(snapshot.tombstonedAt()).isEqualTo(clock.instant());
		assertThat(snapshot.terminatedAt()).isEqualTo(clock.instant());
		assertThat(snapshot.purgeAfter()).isEqualTo(clock.instant().plus(Duration.ofDays(1)));
		assertThat(snapshot.exportPath()).isNotNull();

		Path exportedFile = Path.of(snapshot.exportPath()).resolve("acme.jsonl");
		assertThat(exportedFile).exists();
		String content = Files.readString(exportedFile);
		assertThat(content).contains("\"dataset\":\"tenant_registry\"");
		assertThat(content).contains("\"tenant_id\":\"acme\"");

		TenantDetails stored = tenantStore.get("acme");
		assertThat(stored.status()).isEqualTo(TenantStatus.DELETED);
		assertThat(TenantLifecycleAttributes.isTombstoned(stored)).isTrue();
		assertThat(stored.attributes()).containsEntry(TenantLifecycleAttributes.EXPORT_PATH, snapshot.exportPath());

		assertThat(eventsOf(events, TenantLifecycleEvent.class))
				.extracting(TenantLifecycleEvent::getPhase)
				.contains(TenantLifecycleEvent.Phase.TERMINATING,
						TenantLifecycleEvent.Phase.EXPORTED,
						TenantLifecycleEvent.Phase.TERMINATED);
		assertThat(invalidations).contains("acme:offboard-terminating", "acme:offboard-terminated");
		verify(cache, atLeastOnce()).invalidate("acme");
	}

	@Test
	@DisplayName("terminate is idempotent and does not export twice")
	void terminateIsIdempotent() {
		AtomicInteger exportCalls = new AtomicInteger();
		TenantDataExporter exporter = new TenantDataExporter() {
			@Override
			public ExportFormat format() {
				return ExportFormat.JSONL;
			}

			@Override
			public ExportResult export(TenantDataExportContext context) {
				exportCalls.incrementAndGet();
				return new ExportResult(ExportFormat.JSONL, context.targetDirectory().resolve("x.jsonl"), 0);
			}
		};
		DefaultTenantOffboardingService service = service(List.of(exporter), List.of(), List.of());

		TenantLifecycleSnapshot first = service.terminate(TenantOffboardingRequest.builder("acme").build());
		TenantLifecycleSnapshot second = service.terminate(TenantOffboardingRequest.builder("acme").build());

		assertThat(exportCalls).hasValue(1);
		assertThat(second.state()).isEqualTo(OffboardingState.TERMINATED);
		assertThat(second.terminatedAt()).isEqualTo(first.terminatedAt());
	}

	@Test
	@DisplayName("terminate fails closed when no exporter matches and export-required is true; resume finishes it")
	void terminateFailsClosedWithoutExporterThenResumes() {
		DefaultTenantOffboardingService noExport = service(List.of(), List.of(), List.of());

		assertThatThrownBy(() -> noExport.terminate(TenantOffboardingRequest.builder("acme").build()))
				.isInstanceOf(TenantOffboardingException.class)
				.hasMessageContaining("No TenantDataExporter registered");

		TenantLifecycleSnapshot stuck = lifecycleStore.findSnapshot("acme").orElseThrow();
		assertThat(stuck.state()).isEqualTo(OffboardingState.TERMINATING);
		assertThat(stuck.stage()).isEqualTo(OffboardingStage.REQUESTED);

		DefaultTenantOffboardingService withExport = service(
				List.of(exporterWithSource()), List.of(), List.of());
		TenantLifecycleSnapshot resumed = withExport.resume("acme");

		assertThat(resumed.state()).isEqualTo(OffboardingState.TERMINATED);
		assertThat(resumed.exportPath()).isNotNull();
	}

	@Test
	@DisplayName("export-required=false is an explicit opt-out and skips export")
	void exportOptOutSkipsExport() {
		TenantLifecycleProperties props = new TenantLifecycleProperties();
		props.setExportDirectory(tempDir.toString());
		props.setDefaultRetention(Duration.ofDays(1));
		props.setExportRequired(false);
		DefaultTenantOffboardingService service = service(List.of(), List.of(), List.of(), props);

		TenantLifecycleSnapshot snapshot = service.terminate(TenantOffboardingRequest.builder("acme").build());

		assertThat(snapshot.state()).isEqualTo(OffboardingState.TERMINATED);
		assertThat(snapshot.stage()).isEqualTo(OffboardingStage.TERMINATED);
		assertThat(snapshot.exportPath()).isNull();
		assertThat(service.evidence("acme"))
				.anyMatch(entry -> entry.startsWith("EXPORTED|") && entry.endsWith("exportPathRecorded=false"));
	}

	@Test
	@DisplayName("an exporter that would write only the registry row fails closed; resume with a real source finishes it")
	void exporterWithoutSourceFailsClosedThenResumes() {
		DefaultTenantOffboardingService registryOnly = service(
				List.of(new JsonlTenantDataExporter(List.of())), List.of(), List.of());

		assertThatThrownBy(() -> registryOnly.terminate(TenantOffboardingRequest.builder("acme").build()))
				.isInstanceOf(TenantOffboardingException.class)
				.hasMessageContaining("exports tenant data")
				.hasMessageContaining("TenantDataExportSource")
				.hasMessageContaining("holon.tenant.lifecycle.export-required");

		TenantLifecycleSnapshot stuck = lifecycleStore.findSnapshot("acme").orElseThrow();
		assertThat(stuck.state()).isEqualTo(OffboardingState.TERMINATING);
		assertThat(stuck.stage()).isEqualTo(OffboardingStage.REQUESTED);
		assertThat(stuck.exportPath()).isNull();
		// Nothing was written at all: the export step refuses before creating the tenant directory.
		assertThat(tempDir.resolve("acme")).doesNotExist();

		DefaultTenantOffboardingService withSource = service(List.of(exporterWithSource()), List.of(), List.of());
		TenantLifecycleSnapshot resumed = withSource.resume("acme");

		assertThat(resumed.state()).isEqualTo(OffboardingState.TERMINATED);
		assertThat(resumed.exportPath()).isNotNull();
	}

	@Test
	@DisplayName("export-required=false skips the export even when no exporter would export tenant data")
	void exportOptOutSkipsRegistryOnlyExporter() {
		TenantLifecycleProperties props = new TenantLifecycleProperties();
		props.setExportDirectory(tempDir.toString());
		props.setDefaultRetention(Duration.ofDays(1));
		props.setExportRequired(false);
		DefaultTenantOffboardingService service = service(
				List.of(new JsonlTenantDataExporter(List.of())), List.of(), List.of(), props);

		TenantLifecycleSnapshot snapshot = service.terminate(TenantOffboardingRequest.builder("acme").build());

		assertThat(snapshot.state()).isEqualTo(OffboardingState.TERMINATED);
		assertThat(snapshot.exportPath()).isNull();
		assertThat(tempDir.resolve("acme")).doesNotExist();
	}

	@Test
	@DisplayName("one exporter that exports tenant data is enough; a registry-only exporter alongside it still runs")
	void oneCoveringExporterIsEnough() throws Exception {
		AtomicInteger registryOnlyCalls = new AtomicInteger();
		TenantDataExporter registryOnly = new TenantDataExporter() {
			@Override
			public ExportFormat format() {
				return ExportFormat.JSONL;
			}

			@Override
			public boolean exportsTenantData() {
				return false;
			}

			@Override
			public ExportResult export(TenantDataExportContext context) {
				registryOnlyCalls.incrementAndGet();
				return new ExportResult(ExportFormat.JSONL,
						context.targetDirectory().resolve("registry.jsonl"), 0);
			}
		};
		DefaultTenantOffboardingService service = service(
				List.of(registryOnly, exporterWithSource()), List.of(), List.of());

		TenantLifecycleSnapshot snapshot = service.terminate(TenantOffboardingRequest.builder("acme").build());

		assertThat(snapshot.state()).isEqualTo(OffboardingState.TERMINATED);
		assertThat(snapshot.exportPath()).isNotNull();
		assertThat(registryOnlyCalls).hasValue(1);
		Path exportedFile = Path.of(snapshot.exportPath()).resolve("acme.jsonl");
		assertThat(Files.readString(exportedFile)).contains("\"dataset\":\"demo_rows\"");
	}

	@Test
	@DisplayName("termination cache invalidation and events wait for commit")
	void terminateEventsWaitForCommit() {
		TransactionSynchronizationManager.initSynchronization();
		DefaultTenantOffboardingService service = service(
				List.of(exporterWithSource()), List.of(), List.of());

		service.terminate(TenantOffboardingRequest.builder("acme").build());

		assertThat(events).isEmpty();
		assertThat(invalidations).isEmpty();
		verify(cache, never()).invalidate(anyString());

		TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

		assertThat(eventsOf(events, TenantLifecycleEvent.class)).isNotEmpty();
		assertThat(invalidations).isNotEmpty();
		verify(cache, atLeastOnce()).invalidate("acme");
	}

	@Test
	@DisplayName("reconcile resumes a crash-interrupted TERMINATING tenant")
	void reconcileResumesInterruptedTermination() {
		TenantLifecycleSnapshot crashed = TenantLifecycleSnapshot.builder("acme", OffboardingState.TERMINATING)
				.stage(OffboardingStage.REQUESTED)
				.requestedAt(clock.instant())
				.retention(Duration.ofDays(1))
				.build();
		lifecycleStore.saveSnapshot(crashed);
		AtomicInteger exportCalls = new AtomicInteger();
		TenantDataExporter exporter = new TenantDataExporter() {
			@Override
			public ExportFormat format() {
				return ExportFormat.JSONL;
			}

			@Override
			public ExportResult export(TenantDataExportContext context) {
				exportCalls.incrementAndGet();
				return new ExportResult(ExportFormat.JSONL, context.targetDirectory().resolve("x.jsonl"), 0);
			}
		};
		DefaultTenantOffboardingService service = service(List.of(exporter), List.of(), List.of());

		int processed = service.reconcile();

		assertThat(processed).isEqualTo(1);
		assertThat(exportCalls).hasValue(1);
		TenantLifecycleSnapshot finished = lifecycleStore.findSnapshot("acme").orElseThrow();
		assertThat(finished.state()).isEqualTo(OffboardingState.TERMINATED);
		assertThat(finished.stage()).isEqualTo(OffboardingStage.TERMINATED);
		assertThat(finished.tombstoned()).isTrue();
	}

	// ── Disposition after retention ───────────────────────────────────────────

	@Test
	@DisplayName("DELETE disposition waits for retention, then purges, drops schema, evicts pool and scrubs tombstone")
	void purgeDeleteWaitsForRetentionThenErases() {
		List<String> purged = new ArrayList<>();
		DefaultTenantOffboardingService service = service(
				List.of(exporterWithSource()), List.of(purged::add), List.of());

		TenantLifecycleSnapshot terminated = service.terminate(
				TenantOffboardingRequest.builder("acme").retention(Duration.ofDays(1)).build());

		clock.set(terminated.purgeAfter().minusSeconds(1));
		assertThat(service.reconcile()).isZero();
		assertThat(purged).isEmpty();
		verify(schemaCleanup, never()).dropSchema(anyString());

		clock.set(terminated.purgeAfter());
		assertThat(service.reconcile()).isEqualTo(1);

		assertThat(purged).containsExactly("acme");
		verify(schemaCleanup).dropSchema("acme");
		verify(schemaCleanup).evictTenantPool("acme");

		TenantLifecycleSnapshot completed = lifecycleStore.findSnapshot("acme").orElseThrow();
		assertThat(completed.stage()).isEqualTo(OffboardingStage.COMPLETED);
		assertThat(completed.tombstoned()).isTrue();

		TenantDetails stored = tenantStore.get("acme");
		assertThat(stored.status()).isEqualTo(TenantStatus.DELETED);
		assertThat(stored.name()).isNull();
		assertThat(stored.locale()).isNull();
		assertThat(stored.features()).isEmpty();
		assertThat(stored.attributes()).doesNotContainKey("appKey");
		assertThat(TenantLifecycleAttributes.isTombstoned(stored)).isTrue();

		assertThat(eventsOf(events, TenantLifecycleEvent.class))
				.extracting(TenantLifecycleEvent::getPhase)
				.contains(TenantLifecycleEvent.Phase.PURGED,
						TenantLifecycleEvent.Phase.SCHEMA_DROPPED,
						TenantLifecycleEvent.Phase.COMPLETED);
		verify(cache, atLeastOnce()).invalidate("acme");
		assertThat(invalidations).contains("acme:offboard-completed");
	}

	@Test
	@DisplayName("ANONYMISE disposition runs anonymisers with tenant context and keeps the schema")
	void anonymiseDisposition() {
		List<String> anonymised = new ArrayList<>();
		AtomicReference<String> tenantInScope = new AtomicReference<>();
		TenantDataAnonymizer anonymizer = tenantId -> {
			anonymised.add(tenantId);
			tenantInScope.set(TenantContext.currentTenantId().orElse(null));
		};
		DefaultTenantOffboardingService service = service(
				List.of(exporterWithSource()), List.of(), List.of(anonymizer));

		TenantLifecycleSnapshot terminated = service.terminate(TenantOffboardingRequest.builder("acme")
				.disposition(DataDisposition.ANONYMISE)
				.retention(Duration.ofDays(1))
				.build());
		clock.set(terminated.purgeAfter());
		assertThat(service.reconcile()).isEqualTo(1);

		assertThat(anonymised).containsExactly("acme");
		assertThat(tenantInScope.get()).isEqualTo("acme");
		verify(schemaCleanup, never()).dropSchema(anyString());
		verify(schemaCleanup).evictTenantPool("acme");

		TenantLifecycleSnapshot completed = lifecycleStore.findSnapshot("acme").orElseThrow();
		assertThat(completed.stage()).isEqualTo(OffboardingStage.COMPLETED);
		assertThat(tenantStore.get("acme").name()).isNull();
		assertThat(eventsOf(events, TenantLifecycleEvent.class))
				.extracting(TenantLifecycleEvent::getPhase)
				.contains(TenantLifecycleEvent.Phase.ANONYMISED, TenantLifecycleEvent.Phase.COMPLETED);
		assertThat(service.evidence("acme"))
				.anyMatch(entry -> entry.startsWith("ANONYMISED|")
						&& entry.contains("participants=1")
						&& entry.contains(anonymizer.getClass().getName()));
	}

	@Test
	@DisplayName("a failing purger leaves the stage for retry and records the failure")
	void purgeFailureIsRecordedAndRetried() {
		DefaultTenantOffboardingService failing = service(
				List.of(exporterWithSource()),
				List.of(tenantId -> {
					throw new RuntimeException("purge database unreachable");
				}),
				List.of());

		TenantLifecycleSnapshot terminated = failing.terminate(TenantOffboardingRequest.builder("acme")
				.retention(Duration.ZERO)
				.build());
		clock.set(terminated.purgeAfter().plusSeconds(1));

		assertThat(failing.reconcile()).isZero();
		TenantLifecycleSnapshot afterFailure = lifecycleStore.findSnapshot("acme").orElseThrow();
		assertThat(afterFailure.stage()).isEqualTo(OffboardingStage.TERMINATED);
		assertThat(afterFailure.failure()).contains("purge failed");
		verify(schemaCleanup, never()).dropSchema(anyString());

		List<String> purged = new ArrayList<>();
		DefaultTenantOffboardingService working = service(
				List.of(exporterWithSource()), List.of(purged::add), List.of());
		assertThat(working.reconcile()).isEqualTo(1);
		assertThat(purged).containsExactly("acme");
		assertThat(lifecycleStore.findSnapshot("acme").orElseThrow().stage())
				.isEqualTo(OffboardingStage.COMPLETED);
	}

	@Test
	@DisplayName("ANONYMISE with no anonymiser fails closed, records the failure and can be retried")
	void anonymiseWithoutAnonymiserFailsClosed() {
		DefaultTenantOffboardingService service = service(
				List.of(exporterWithSource()), List.of(), List.of());

		TenantLifecycleSnapshot terminated = service.terminate(TenantOffboardingRequest.builder("acme")
				.disposition(DataDisposition.ANONYMISE)
				.retention(Duration.ZERO)
				.build());
		clock.set(terminated.purgeAfter().plusSeconds(1));

		assertThat(service.reconcile()).isZero();
		TenantLifecycleSnapshot failed = lifecycleStore.findSnapshot("acme").orElseThrow();
		assertThat(failed.stage()).isEqualTo(OffboardingStage.TERMINATED);
		assertThat(failed.failure())
				.contains("No TenantDataAnonymizer registered")
				.contains("holon.tenant.lifecycle.anonymise-required");
		// Nothing was anonymised or scrubbed, and the disposition is not recorded as applied.
		assertThat(tenantStore.get("acme").name()).isEqualTo("Acme Corporation");
		verify(schemaCleanup, never()).dropSchema(anyString());

		List<String> anonymised = new ArrayList<>();
		DefaultTenantOffboardingService working = service(
				List.of(exporterWithSource()), List.of(),
				List.of(anonymised::add));
		assertThat(working.reconcile()).isEqualTo(1);
		assertThat(anonymised).containsExactly("acme");
		assertThat(lifecycleStore.findSnapshot("acme").orElseThrow().stage())
				.isEqualTo(OffboardingStage.COMPLETED);
	}

	@Test
	@DisplayName("DELETE with no purger and no schema cleanup fails closed and records the failure")
	void deleteWithoutErasureParticipantFailsClosed() {
		DefaultTenantOffboardingService service = service(
				List.of(exporterWithSource()), List.of(), List.of(),
				properties, null);

		TenantLifecycleSnapshot terminated = service.terminate(TenantOffboardingRequest.builder("acme")
				.disposition(DataDisposition.DELETE)
				.retention(Duration.ZERO)
				.build());
		clock.set(terminated.purgeAfter().plusSeconds(1));

		assertThat(service.reconcile()).isZero();
		TenantLifecycleSnapshot failed = lifecycleStore.findSnapshot("acme").orElseThrow();
		assertThat(failed.stage()).isEqualTo(OffboardingStage.TERMINATED);
		assertThat(failed.failure())
				.contains("No TenantDataPurger")
				.contains("holon.tenant.lifecycle.purge-required");
		assertThat(tenantStore.get("acme").name()).isEqualTo("Acme Corporation");
	}

	@Test
	@DisplayName("a registered TenantSchemaCleanup counts as a DELETE erasure participant")
	void schemaCleanupCountsAsPurgeParticipant() {
		DefaultTenantOffboardingService service = service(
				List.of(exporterWithSource()), List.of(), List.of());

		TenantLifecycleSnapshot terminated = service.terminate(TenantOffboardingRequest.builder("acme")
				.disposition(DataDisposition.DELETE)
				.retention(Duration.ZERO)
				.build());
		clock.set(terminated.purgeAfter().plusSeconds(1));

		assertThat(service.reconcile()).isEqualTo(1);
		verify(schemaCleanup).dropSchema("acme");
		verify(schemaCleanup).evictTenantPool("acme");
		assertThat(lifecycleStore.findSnapshot("acme").orElseThrow().stage())
				.isEqualTo(OffboardingStage.COMPLETED);
	}

	@Test
	@DisplayName("a TenantSchemaCleanup that cannot drop a schema does not count as an erasure participant")
	void schemaCleanupThatCannotDropIsNotAParticipant() {
		TenantSchemaCleanup incapable = mock(TenantSchemaCleanup.class);
		when(incapable.canDropSchema()).thenReturn(false);
		DefaultTenantOffboardingService service = service(
				List.of(exporterWithSource()), List.of(), List.of(), properties, incapable);

		TenantLifecycleSnapshot terminated = service.terminate(TenantOffboardingRequest.builder("acme")
				.disposition(DataDisposition.DELETE)
				.retention(Duration.ZERO)
				.build());
		clock.set(terminated.purgeAfter().plusSeconds(1));

		assertThat(service.reconcile()).isZero();
		TenantLifecycleSnapshot failed = lifecycleStore.findSnapshot("acme").orElseThrow();
		assertThat(failed.stage()).isEqualTo(OffboardingStage.TERMINATED);
		assertThat(failed.failure()).contains("holon.tenant.lifecycle.purge-required");
		verify(incapable, never()).dropSchema(anyString());
		assertThat(tenantStore.get("acme").name()).isEqualTo("Acme Corporation");
	}

	@Test
	@DisplayName("a purger alone completes DELETE when the schema cleanup cannot drop; no SCHEMA_DROPPED event is claimed")
	void purgerAloneCompletesWhenSchemaCannotBeDropped() {
		TenantSchemaCleanup incapable = mock(TenantSchemaCleanup.class);
		when(incapable.canDropSchema()).thenReturn(false);
		List<String> purged = new ArrayList<>();
		DefaultTenantOffboardingService service = service(
				List.of(exporterWithSource()), List.of(purged::add), List.of(),
				properties, incapable);

		TenantLifecycleSnapshot terminated = service.terminate(TenantOffboardingRequest.builder("acme")
				.disposition(DataDisposition.DELETE)
				.retention(Duration.ZERO)
				.build());
		clock.set(terminated.purgeAfter().plusSeconds(1));

		assertThat(service.reconcile()).isEqualTo(1);
		assertThat(purged).containsExactly("acme");
		verify(incapable, never()).dropSchema(anyString());
		assertThat(lifecycleStore.findSnapshot("acme").orElseThrow().stage())
				.isEqualTo(OffboardingStage.COMPLETED);
		assertThat(eventsOf(events, TenantLifecycleEvent.class))
				.extracting(TenantLifecycleEvent::getPhase)
				.doesNotContain(TenantLifecycleEvent.Phase.SCHEMA_DROPPED);
		assertThat(service.evidence("acme"))
				.anyMatch(entry -> entry.startsWith("SCHEMA_DROPPED|") && entry.endsWith("schemaDropped=false"));
	}

	@Test
	@DisplayName("purge-required=false is an unsafe opt-out that records DELETE without erasing")
	void purgeOptOutRestoresPreviousBehaviour() {
		TenantLifecycleProperties props = new TenantLifecycleProperties();
		props.setExportDirectory(tempDir.toString());
		props.setPurgeRequired(false);
		DefaultTenantOffboardingService service = service(
				List.of(exporterWithSource()), List.of(), List.of(), props, null);

		TenantLifecycleSnapshot terminated = service.terminate(TenantOffboardingRequest.builder("acme")
				.disposition(DataDisposition.DELETE)
				.retention(Duration.ZERO)
				.build());
		clock.set(terminated.purgeAfter().plusSeconds(1));

		assertThat(service.reconcile()).isEqualTo(1);
		TenantLifecycleSnapshot completed = lifecycleStore.findSnapshot("acme").orElseThrow();
		assertThat(completed.stage()).isEqualTo(OffboardingStage.COMPLETED);
		assertThat(completed.failure()).isNull();
	}

	@Test
	@DisplayName("anonymise-required=false is an unsafe opt-out that records ANONYMISE without anonymising")
	void anonymiseOptOutRestoresPreviousBehaviour() {
		TenantLifecycleProperties props = new TenantLifecycleProperties();
		props.setExportDirectory(tempDir.toString());
		props.setAnonymiseRequired(false);
		DefaultTenantOffboardingService service = service(
				List.of(exporterWithSource()), List.of(), List.of(), props);

		TenantLifecycleSnapshot terminated = service.terminate(TenantOffboardingRequest.builder("acme")
				.disposition(DataDisposition.ANONYMISE)
				.retention(Duration.ZERO)
				.build());
		clock.set(terminated.purgeAfter().plusSeconds(1));

		assertThat(service.reconcile()).isEqualTo(1);
		TenantLifecycleSnapshot completed = lifecycleStore.findSnapshot("acme").orElseThrow();
		assertThat(completed.stage()).isEqualTo(OffboardingStage.COMPLETED);
		assertThat(completed.failure()).isNull();
	}

	@Test
	@DisplayName("disposition participant requirements default to fail closed")
	void dispositionDefaultsAreFailClosed() {
		TenantLifecycleProperties defaults = new TenantLifecycleProperties();
		assertThat(defaults.isExportRequired()).isTrue();
		assertThat(defaults.isAnonymiseRequired()).isTrue();
		assertThat(defaults.isPurgeRequired()).isTrue();
	}

	@Test
	@DisplayName("tombstoned tenants cannot be suspended again and repeated terminate is a no-op")
	void tombstonedTenantGuards() {
		DefaultTenantOffboardingService service = service(
				List.of(exporterWithSource()), List.of(), List.of());

		service.terminate(TenantOffboardingRequest.builder("acme").build());

		assertThat(service.isTombstoned("acme")).isTrue();
		assertThatThrownBy(() -> service.suspend("acme", "again"))
				.isInstanceOf(IllegalStateException.class);
		assertThat(service.terminate(TenantOffboardingRequest.builder("acme").build()).state())
				.isEqualTo(OffboardingState.TERMINATED);
	}

	@Test
	@DisplayName("status is empty for a tenant with no lifecycle record")
	void statusEmptyWithoutLifecycleRecord() {
		DefaultTenantOffboardingService service = service(List.of(), List.of(), List.of());

		assertThat(service.status("acme")).isEmpty();
		assertThat(service.isTombstoned("acme")).isFalse();
	}

	// ── Purger capability and durable evidence ────────────────────────────────

	@Test
	@DisplayName("a purger that reports canPurge == false is skipped and does not count as a participant")
	void incapablePurgerIsSkippedAndFailsClosed() {
		RecordingPurger incapable = new RecordingPurger(false);
		DefaultTenantOffboardingService service = service(
				List.of(exporterWithSource()), List.of(incapable), List.of(), properties, null);

		TenantLifecycleSnapshot terminated = service.terminate(TenantOffboardingRequest.builder("acme")
				.disposition(DataDisposition.DELETE)
				.retention(Duration.ZERO)
				.build());
		clock.set(terminated.purgeAfter().plusSeconds(1));

		assertThat(service.reconcile()).isZero();
		assertThat(incapable.purged).isEmpty();
		TenantLifecycleSnapshot failed = lifecycleStore.findSnapshot("acme").orElseThrow();
		assertThat(failed.stage()).isEqualTo(OffboardingStage.TERMINATED);
		assertThat(failed.failure())
				.contains("No TenantDataPurger")
				.contains("holon.tenant.lifecycle.purge-required")
				.contains(RecordingPurger.class.getName());
		assertThat(service.evidence("acme")).noneMatch(entry -> entry.startsWith("PURGED|"));
	}

	@Test
	@DisplayName("Mockito purgers count only when canPurge is stubbed true")
	void mockPurgerCapabilityMustBeStubbed() {
		TenantDataPurger unstubbed = mock(TenantDataPurger.class);
		TenantDataPurger capable = mock(TenantDataPurger.class);
		when(capable.canPurge("acme")).thenReturn(true);
		DefaultTenantOffboardingService service = service(
				List.of(exporterWithSource()), List.of(unstubbed, capable), List.of(), properties, null);

		TenantLifecycleSnapshot terminated = service.terminate(TenantOffboardingRequest.builder("acme")
				.disposition(DataDisposition.DELETE)
				.retention(Duration.ZERO)
				.build());
		clock.set(terminated.purgeAfter().plusSeconds(1));

		assertThat(service.reconcile()).isEqualTo(1);
		verify(capable).purge("acme");
		verify(unstubbed, never()).purge(anyString());
		TenantLifecycleSnapshot completed = lifecycleStore.findSnapshot("acme").orElseThrow();
		assertThat(completed.stage()).isEqualTo(OffboardingStage.COMPLETED);
		assertThat(service.evidence("acme"))
				.anyMatch(entry -> entry.startsWith("PURGED|") && entry.contains("participants=1"));
	}

	@Test
	@DisplayName("offboarding records one durable evidence entry per checkpoint without personal data")
	void offboardingRecordsEvidencePerCheckpoint() {
		List<String> erased = new ArrayList<>();
		TenantTableDataAccess access = new TenantTableDataAccess() {
			@Override
			public List<TenantTableDescriptor> tables() {
				return List.of(TenantTableDescriptor.of("tenant_users", "tenant_id", "tenant-users"));
			}

			@Override
			public boolean canErase(String tenantId) {
				return true;
			}

			@Override
			public List<String> uncoveredTables(String tenantId) {
				return List.of("tenant_billing_invoice_sequence");
			}

			@Override
			public int erase(String tenantId) {
				erased.add(tenantId);
				return 2;
			}

			@Override
			public Map<String, List<Map<String, Object>>> readDatasets(String tenantId) {
				return Map.of();
			}
		};
		TenantTableDataPurger bridge = new TenantTableDataPurger(access);
		DefaultTenantOffboardingService service = service(
				List.of(exporterWithSource()), List.of(bridge), List.of());

		service.suspend("acme", "customer PII secret reason");
		TenantLifecycleSnapshot terminated = service.terminate(TenantOffboardingRequest.builder("acme")
				.reason("customer PII secret reason")
				.disposition(DataDisposition.DELETE)
				.retention(Duration.ZERO)
				.build());
		clock.set(terminated.purgeAfter().plusSeconds(1));
		assertThat(service.reconcile()).isEqualTo(1);

		List<String> evidence = service.evidence("acme");
		assertThat(evidence).hasSize(7);
		assertThat(evidence)
				.extracting(entry -> entry.substring(0, entry.indexOf('|')))
				.containsExactly("SUSPENDING", "TERMINATING", "EXPORTED", "TERMINATED",
						"PURGED", "SCHEMA_DROPPED", "COMPLETED");
		for (String entry : evidence) {
			assertThat(entry.split("\\|", -1)).hasSize(3);
		}
		assertThat(evidence).noneMatch(entry -> entry.contains("customer PII secret reason"));
		assertThat(evidence).noneMatch(entry -> entry.contains("Acme Corporation"));
		assertThat(evidence).noneMatch(entry -> entry.contains("en-AU"));
		assertThat(evidence).noneMatch(entry -> entry.contains("keep-me"));
		assertThat(evidence.get(2)).contains("format=JSONL").contains("exportPathRecorded=true");
		assertThat(evidence.get(4))
				.contains("participants=1")
				.contains(TenantTableDataPurger.class.getName())
				.contains("uncovered=tenant_billing_invoice_sequence");
		assertThat(evidence.get(5)).contains("schemaDropped=true");
		assertThat(evidence.get(6)).contains("disposition=DELETE");
		assertThat(erased).containsExactly("acme");

		// The scrubbed tombstone keeps the evidence even though every identifying field is gone.
		TenantDetails stored = tenantStore.get("acme");
		assertThat(stored.name()).isNull();
		assertThat(TenantLifecycleAttributes.evidenceOf(stored)).isEqualTo(evidence);
	}

	// ── Test clock ────────────────────────────────────────────────────────────

	static final class MutableClock extends Clock {

		private Instant instant;

		MutableClock(Instant instant) {
			this.instant = instant;
		}

		void set(Instant instant) {
			this.instant = instant;
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return instant;
		}
	}

	/** A purger with an explicit capability and a record of the calls it received. */
	private static final class RecordingPurger implements TenantDataPurger {

		private final List<String> purged = new ArrayList<>();
		private final boolean capable;

		RecordingPurger(boolean capable) {
			this.capable = capable;
		}

		@Override
		public boolean canPurge(String tenantId) {
			return capable;
		}

		@Override
		public void purge(String tenantId) {
			purged.add(tenantId);
		}
	}
}

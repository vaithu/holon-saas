package com.holonplatform.multitenant.admin;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.admin.internal.TenantDetailsDatastoreHelper;
import com.holonplatform.multitenant.admin.internal.TenantLifecycleStore;
import com.holonplatform.multitenant.lifecycle.DataDisposition;
import com.holonplatform.multitenant.lifecycle.ExportFormat;
import com.holonplatform.multitenant.lifecycle.OffboardingStage;
import com.holonplatform.multitenant.lifecycle.OffboardingState;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleAttributes;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleSnapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TenantLifecycleStoreTest {

	private Map<String, TenantDetails> store;
	private TenantLifecycleStore lifecycleStore;

	@BeforeEach
	void setUp() {
		store = new ConcurrentHashMap<>();
		TenantDetailsDatastoreHelper helper = mock(TenantDetailsDatastoreHelper.class);
		when(helper.save(any(TenantDetails.class))).thenAnswer(inv -> {
			TenantDetails tenant = inv.getArgument(0);
			store.put(tenant.tenantId(), tenant);
			return tenant;
		});
		when(helper.findById(anyString())).thenAnswer(inv ->
				Optional.ofNullable(store.get((String) inv.getArgument(0))));
		when(helper.findAll()).thenAnswer(inv -> new ArrayList<>(store.values()));
		lifecycleStore = new TenantLifecycleStore(helper);
	}

	private static TenantDetails tenant(String id) {
		return TenantDetails.builder(id)
				.name("Acme Corporation")
				.plan(TenantPlan.PROFESSIONAL)
				.status(TenantStatus.ACTIVE)
				.locale("en-AU")
				.timezone("Australia/Sydney")
				.theme("dark")
				.feature("API_ACCESS")
				.attribute("appKey", "keep-me")
				.build();
	}

	@Test
	@DisplayName("saveSnapshot preserves application attributes and maps state onto TenantStatus")
	void saveSnapshotPreservesAttributesAndMapsStatus() {
		store.put("acme", tenant("acme"));
		Instant now = Instant.parse("2026-01-01T00:00:00Z");
		TenantLifecycleSnapshot snapshot = TenantLifecycleSnapshot.builder("acme", OffboardingState.TERMINATING)
				.stage(OffboardingStage.REQUESTED)
				.disposition(DataDisposition.ANONYMISE)
				.retention(Duration.ofDays(7))
				.reason("contract ended")
				.requestedAt(now)
				.exportFormat(ExportFormat.CSV)
				.build();

		lifecycleStore.saveSnapshot(snapshot);

		TenantDetails saved = store.get("acme");
		assertThat(saved.status()).isEqualTo(TenantStatus.SUSPENDED);
		assertThat(saved.name()).isEqualTo("Acme Corporation");
		assertThat(saved.attributes()).containsEntry("appKey", "keep-me");
		assertThat(saved.attributes()).containsEntry(TenantLifecycleAttributes.STATE, "TERMINATING");
		assertThat(saved.attributes()).containsEntry(TenantLifecycleAttributes.STAGE, "REQUESTED");
		assertThat(saved.attributes()).containsEntry(TenantLifecycleAttributes.DISPOSITION, "ANONYMISE");
		assertThat(saved.attributes()).containsEntry(TenantLifecycleAttributes.RETENTION, "PT168H");
		assertThat(saved.attributes()).containsEntry(TenantLifecycleAttributes.EXPORT_FORMAT, "CSV");
		assertThat(saved.attributes()).containsEntry(TenantLifecycleAttributes.REASON, "contract ended");
	}

	@Test
	@DisplayName("findSnapshot decodes every field round-trip")
	void findSnapshotRoundTrip() {
		store.put("acme", tenant("acme"));
		Instant requested = Instant.parse("2026-01-01T01:00:00Z");
		Instant terminated = Instant.parse("2026-01-02T01:00:00Z");
		TenantLifecycleSnapshot snapshot = TenantLifecycleSnapshot.builder("acme", OffboardingState.TERMINATED)
				.stage(OffboardingStage.TERMINATED)
				.disposition(DataDisposition.DELETE)
				.retention(Duration.ofDays(30))
				.reason("trial abuse")
				.requestedAt(requested)
				.suspendedAt(requested.plusSeconds(5))
				.terminatedAt(terminated)
				.purgeAfter(terminated.plus(Duration.ofDays(30)))
				.exportFormat(ExportFormat.JSONL)
				.exportPath("/exports/acme")
				.tombstoned(true)
				.tombstonedAt(terminated)
				.build();

		lifecycleStore.saveSnapshot(snapshot);

		assertThat(lifecycleStore.findSnapshot("acme")).contains(snapshot);
		assertThat(lifecycleStore.findAllSnapshots()).containsExactly(snapshot);
		assertThat(store.get("acme").status()).isEqualTo(TenantStatus.DELETED);
	}

	@Test
	@DisplayName("saveScrubbedSnapshot clears identifying fields and keeps only the tombstone lifecycle keys")
	void saveScrubbedSnapshotClearsIdentifyingFields() {
		store.put("acme", tenant("acme"));
		Instant terminated = Instant.parse("2026-01-02T01:00:00Z");
		TenantLifecycleSnapshot snapshot = TenantLifecycleSnapshot.builder("acme", OffboardingState.TERMINATED)
				.stage(OffboardingStage.COMPLETED)
				.disposition(DataDisposition.DELETE)
				.retention(Duration.ofDays(30))
				.reason("contract ended")
				.terminatedAt(terminated)
				.purgeAfter(terminated.plus(Duration.ofDays(30)))
				.tombstoned(true)
				.tombstonedAt(terminated)
				.build();

		lifecycleStore.saveScrubbedSnapshot(snapshot);

		TenantDetails scrubbed = store.get("acme");
		assertThat(scrubbed.tenantId()).isEqualTo("acme");
		assertThat(scrubbed.status()).isEqualTo(TenantStatus.DELETED);
		assertThat(scrubbed.name()).isNull();
		assertThat(scrubbed.locale()).isNull();
		assertThat(scrubbed.timezone()).isNull();
		assertThat(scrubbed.theme()).isNull();
		assertThat(scrubbed.features()).isEmpty();
		assertThat(scrubbed.attributes()).doesNotContainKey("appKey");
		assertThat(scrubbed.attributes()).containsEntry(TenantLifecycleAttributes.TOMBSTONE, "true");
		assertThat(TenantLifecycleAttributes.isTombstoned(scrubbed)).isTrue();
		// Non-identifying plan is retained for reporting, but the free-text reason is dropped.
		assertThat(scrubbed.plan()).isEqualTo(TenantPlan.PROFESSIONAL);
		assertThat(scrubbed.attributes()).doesNotContainKey(TenantLifecycleAttributes.REASON);
		TenantLifecycleSnapshot decoded = lifecycleStore.findSnapshot("acme").orElseThrow();
		assertThat(decoded.state()).isEqualTo(OffboardingState.TERMINATED);
		assertThat(decoded.stage()).isEqualTo(OffboardingStage.COMPLETED);
		assertThat(decoded.tombstoned()).isTrue();
	}

	@Test
	@DisplayName("evidence is appended, preserved through the scrubbed tombstone save and capped at the newest entries")
	void evidencePreservedThroughScrubAndCapped() {
		store.put("acme", tenant("acme"));
		Instant at = Instant.parse("2026-01-01T00:00:00Z");
		TenantLifecycleSnapshot snapshot = TenantLifecycleSnapshot.builder("acme", OffboardingState.TERMINATED)
				.stage(OffboardingStage.COMPLETED)
				.tombstoned(true)
				.build();

		lifecycleStore.saveSnapshot(snapshot,
				TenantLifecycleAttributes.evidenceEntry("TERMINATING", at, "disposition=DELETE"));
		assertThat(TenantLifecycleAttributes.evidenceOf(store.get("acme")))
				.containsExactly("TERMINATING|2026-01-01T00:00:00Z|disposition=DELETE");

		lifecycleStore.saveScrubbedSnapshot(snapshot,
				TenantLifecycleAttributes.evidenceEntry("COMPLETED", at.plusSeconds(10),
						"disposition=DELETE"));

		TenantDetails scrubbed = store.get("acme");
		assertThat(scrubbed.name()).isNull();
		assertThat(scrubbed.attributes()).doesNotContainKey("appKey");
		List<String> evidence = TenantLifecycleAttributes.evidenceOf(scrubbed);
		assertThat(evidence).hasSize(2);
		assertThat(evidence.get(0)).startsWith("TERMINATING|");
		assertThat(evidence.get(1)).startsWith("COMPLETED|");
		assertThat(scrubbed.attributes())
				.containsEntry(TenantLifecycleAttributes.evidenceKey(1), evidence.get(0))
				.containsEntry(TenantLifecycleAttributes.evidenceKey(2), evidence.get(1));

		for (int i = 0; i < 30; i++) {
			lifecycleStore.saveSnapshot(snapshot,
					TenantLifecycleAttributes.evidenceEntry("STEP_" + i, at.plusSeconds(20 + i), "n=" + i));
		}

		List<String> capped = TenantLifecycleAttributes.evidenceOf(store.get("acme"));
		assertThat(capped).hasSize(TenantLifecycleAttributes.MAX_EVIDENCE_ENTRIES);
		assertThat(capped.get(0)).startsWith("STEP_10|");
		assertThat(capped.get(capped.size() - 1)).startsWith("STEP_29|");
		assertThat(store.get("acme").attributes()).doesNotContainKey(
				TenantLifecycleAttributes.evidenceKey(TenantLifecycleAttributes.MAX_EVIDENCE_ENTRIES + 1));
	}

	@Test
	@DisplayName("evidence entries keep the three-field shape and strip line breaks and pipes")
	void evidenceEntrySanitisesFields() {
		String entry = TenantLifecycleAttributes.evidenceEntry("EXPORTED",
				Instant.parse("2026-01-01T00:00:00Z"), "a|b\nc\r\n");

		assertThat(entry).isEqualTo("EXPORTED|2026-01-01T00:00:00Z|a/b c");
		assertThat(entry.split("\\|", -1)).hasSize(3);
	}

	@Test
	@DisplayName("a tenant without lifecycle attributes has no snapshot")
	void noLifecycleAttributes() {
		store.put("acme", tenant("acme"));

		assertThat(lifecycleStore.findSnapshot("acme")).isEmpty();
		assertThat(lifecycleStore.findSnapshot("missing")).isEmpty();
		assertThat(lifecycleStore.findAllSnapshots()).isEmpty();
	}

	@Test
	@DisplayName("corrupt lifecycle state fails closed instead of being treated as active")
	void corruptStateFailsClosed() {
		store.put("acme", tenant("acme").toBuilder()
				.attribute(TenantLifecycleAttributes.STATE, "NOT_A_STATE")
				.build());

		assertThatThrownBy(() -> lifecycleStore.findSnapshot("acme"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("NOT_A_STATE");
	}
}

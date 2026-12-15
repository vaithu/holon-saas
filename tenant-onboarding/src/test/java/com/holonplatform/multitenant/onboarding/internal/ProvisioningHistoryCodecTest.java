package com.holonplatform.multitenant.onboarding.internal;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleAttributes;
import com.holonplatform.multitenant.onboarding.ProvisioningHistoryEntry;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Unit tests for {@link ProvisioningHistoryCodec}: the attribute is observability data written
 * during the most failure-prone operation in the framework, so the codec must never throw on
 * corrupt input and must keep the attribute bounded.
 */
class ProvisioningHistoryCodecTest {

	private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

	@Test
	void roundTrip_preservesOrderFieldsAndNullDetail() {
		List<ProvisioningHistoryEntry> entries = List.of(
				new ProvisioningHistoryEntry(T0, ProvisioningHistoryEntry.PROVISIONING_STARTED, "onboard requested"),
				new ProvisioningHistoryEntry(T0.plusSeconds(5), ProvisioningHistoryEntry.PROVISIONING_FAILED, null));

		String json = ProvisioningHistoryCodec.encode(entries);
		List<ProvisioningHistoryEntry> decoded = ProvisioningHistoryCodec.decode(json);

		assertThat(decoded).containsExactlyElementsOf(entries);
	}

	@Test
	void decode_missingOrBlank_returnsEmpty() {
		assertThat(ProvisioningHistoryCodec.decode(null)).isEmpty();
		assertThat(ProvisioningHistoryCodec.decode("   ")).isEmpty();
		assertThat(ProvisioningHistoryCodec.decode("[]")).isEmpty();
	}

	@Test
	void decode_corruptJson_returnsEmptyInsteadOfThrowing() {
		assertThatCode(() -> ProvisioningHistoryCodec.decode("{not-json"))
				.doesNotThrowAnyException();
		assertThat(ProvisioningHistoryCodec.decode("{not-json")).isEmpty();
		assertThat(ProvisioningHistoryCodec.decode("[{\"event\":\"X\"}]")).isEmpty();
	}

	@Test
	void append_keepsNewestEntriesWithinCap() {
		String json = null;
		int total = ProvisioningHistoryCodec.MAX_ENTRIES + 5;
		for (int i = 0; i < total; i++) {
			json = ProvisioningHistoryCodec.append(json,
					new ProvisioningHistoryEntry(T0.plusSeconds(i), "E" + i, null));
		}

		List<ProvisioningHistoryEntry> decoded = ProvisioningHistoryCodec.decode(json);

		assertThat(decoded).hasSize(ProvisioningHistoryCodec.MAX_ENTRIES);
		assertThat(decoded.getFirst().event()).isEqualTo("E5");
		assertThat(decoded.getLast().event()).isEqualTo("E" + (total - 1));
	}

	@Test
	void append_toTenant_preservesOtherAttributes() {
		TenantDetails tenant = TenantDetails.builder("acme")
				.plan(TenantPlan.FREE)
				.attribute("industry", "tech")
				.build();

		TenantDetails updated = ProvisioningHistoryCodec.append(tenant,
				new ProvisioningHistoryEntry(T0, ProvisioningHistoryEntry.PROVISIONING_STARTED, null));

		assertThat(updated.attributes()).containsEntry("industry", "tech");
		assertThat(updated.attributes()).containsKey(TenantLifecycleAttributes.PROVISIONING_HISTORY);
		assertThat(ProvisioningHistoryCodec.decode(
				updated.attributes().get(TenantLifecycleAttributes.PROVISIONING_HISTORY)))
				.extracting(ProvisioningHistoryEntry::event)
				.containsExactly(ProvisioningHistoryEntry.PROVISIONING_STARTED);
		assertThat(tenant.attributes()).doesNotContainKey(TenantLifecycleAttributes.PROVISIONING_HISTORY);
	}

	@Test
	void append_fromMissingHistory_startsANewArray() {
		// (String) cast: append is overloaded on String and TenantDetails, and a bare null is ambiguous.
		String encoded = ProvisioningHistoryCodec.append((String) null,
				new ProvisioningHistoryEntry(T0, ProvisioningHistoryEntry.PROVISIONING_STARTED, null));

		assertThat(ProvisioningHistoryCodec.decode(encoded))
				.extracting(ProvisioningHistoryEntry::event)
				.containsExactly(ProvisioningHistoryEntry.PROVISIONING_STARTED);
	}
}

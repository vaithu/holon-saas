package com.holonplatform.multitenant.admin.console;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleAttributes;

import org.junit.jupiter.api.Test;

/**
 * What a retention row says about a tombstoned tenant's data.
 *
 * <p>The clock is passed in, because "the retention window has elapsed" is a statement about now
 * and a test that reads the real clock stops being a test.
 */
class TenantRetentionTest {

	private static final Instant NOW = Instant.parse("2026-06-01T12:00:00Z");

	@Test
	void aTenantWhoseRetentionHasNotElapsedIsKeptOnPurpose() {
		TenantRetention row = TenantRetention.of(tombstone("DELETE", "TERMINATED", "2026-01-01T00:00:00Z",
				"2026-12-01T00:00:00Z", "PT720H", null), NOW);

		assertThat(row.state()).isEqualTo(TenantRetention.State.RETENTION_RUNNING);
		assertThat(row.getSummary()).isEqualTo("Kept until 2026-12-01 00:00 UTC (30 days, delete).");
		assertThat(row.getDisposition()).isEqualTo("Delete");
		assertThat(row.getTerminatedAt()).isEqualTo("2026-01-01 00:00 UTC");
		assertThat(row.getPurgeAfter()).isEqualTo("2026-12-01 00:00 UTC");
	}

	@Test
	void aTenantWhoseRetentionHasElapsedWaitsForTheReaper() {
		TenantRetention row = TenantRetention.of(tombstone("DELETE", "TERMINATED", "2025-01-01T00:00:00Z",
				"2025-02-01T00:00:00Z", "PT720H", null), NOW);

		assertThat(row.state()).isEqualTo(TenantRetention.State.RETENTION_ELAPSED);
		assertThat(row.getSummary())
				.isEqualTo("Retention ended 2025-02-01 00:00 UTC; awaiting the reaper (delete).");
	}

	@Test
	void aTenantWhoseDataWasErasedSaysWhatIsLeft() {
		TenantRetention deleted = TenantRetention.of(tombstone("DELETE", "DISPOSITION_APPLIED",
				"2025-01-01T00:00:00Z", "2025-02-01T00:00:00Z", "PT720H", null), NOW);
		TenantRetention anonymised = TenantRetention.of(tombstone("ANONYMISE", "DISPOSITION_APPLIED",
				"2025-01-01T00:00:00Z", "2025-02-01T00:00:00Z", "PT720H", null), NOW);

		assertThat(deleted.state()).isEqualTo(TenantRetention.State.DISPOSITION_APPLIED);
		assertThat(deleted.getSummary()).isEqualTo("Data erased; dropping the tenant schema is still to come.");
		assertThat(anonymised.getSummary()).isEqualTo("Data anonymised; the remaining steps are still to come.");
	}

	@Test
	void aCompletedOffboardingIsTerminal() {
		TenantRetention row = TenantRetention.of(tombstone("DELETE", "COMPLETED", "2025-01-01T00:00:00Z",
				"2025-02-01T00:00:00Z", "PT720H", null), NOW);

		assertThat(row.state()).isEqualTo(TenantRetention.State.COMPLETED);
		assertThat(row.getSummary()).isEqualTo("Offboarding complete; the record is kept as evidence.");
	}

	@Test
	void aFailedStepIsReportedWithItsReason() {
		TenantRetention row = TenantRetention.of(tombstone("DELETE", "TERMINATED", "2025-01-01T00:00:00Z",
				"2025-02-01T00:00:00Z", "PT720H", "a purger refused the tenant"), NOW);

		assertThat(row.state()).isEqualTo(TenantRetention.State.FAILED);
		assertThat(row.getSummary()).isEqualTo("The last step failed: a purger refused the tenant");
	}

	@Test
	void aRecordWithoutARetentionDeadlineSaysSo() {
		TenantRetention row = TenantRetention.of(TenantDetails.builder("acme")
				.status(TenantStatus.DELETED)
				.attribute(TenantLifecycleAttributes.TOMBSTONE, "true")
				.attribute(TenantLifecycleAttributes.STAGE, "TERMINATED")
				.build(), NOW);

		assertThat(row.state()).isEqualTo(TenantRetention.State.UNKNOWN);
		assertThat(row.getSummary()).isEqualTo("No retention deadline is recorded, so nothing says when the data goes.");
		assertThat(row.getPurgeAfter()).isEqualTo("—");
	}

	@Test
	void aTenantThatIsNotTombstonedGetsNoRetentionStory() {
		TenantRetention row = TenantRetention.of(TenantDetails.builder("acme").status(TenantStatus.ACTIVE).build(), NOW);

		assertThat(row.state()).isEqualTo(TenantRetention.State.UNKNOWN);
		assertThat(row.getSummary()).isEqualTo("Not tombstoned, so the record says nothing about retention.");
	}

	@Test
	void anUnreadableRecordIsReportedRatherThanGuessed() {
		TenantRetention row = TenantRetention.of(TenantDetails.builder("acme")
				.status(TenantStatus.DELETED)
				.attribute(TenantLifecycleAttributes.TOMBSTONE, "true")
				.attribute(TenantLifecycleAttributes.STAGE, "TERMINATED")
				.attribute(TenantLifecycleAttributes.PURGE_AFTER, "whenever")
				.build(), NOW);

		assertThat(row.state()).isEqualTo(TenantRetention.State.UNKNOWN);
		assertThat(row.getSummary()).startsWith("The record could not be read:");
	}

	@Test
	void aScrubbedNameFallsBackToTheId() {
		TenantDetails scrubbed = tombstone("DELETE", "COMPLETED", "2025-01-01T00:00:00Z", "2025-02-01T00:00:00Z",
				"PT720H", null).toBuilder().name(null).build();

		assertThat(TenantRetention.of(scrubbed, NOW).getTenant()).isEqualTo("acme");
	}

	private static TenantDetails tombstone(String disposition, String stage, String terminatedAt, String purgeAfter,
			String retention, String failure) {
		TenantDetails.Builder builder = TenantDetails.builder("acme")
				.name("Acme Corporation")
				.plan(TenantPlan.FREE)
				.status(TenantStatus.DELETED)
				.attribute(TenantLifecycleAttributes.TOMBSTONE, "true")
				.attribute(TenantLifecycleAttributes.STATE, "TERMINATED")
				.attribute(TenantLifecycleAttributes.DISPOSITION, disposition)
				.attribute(TenantLifecycleAttributes.STAGE, stage)
				.attribute(TenantLifecycleAttributes.TERMINATED_AT, terminatedAt)
				.attribute(TenantLifecycleAttributes.PURGE_AFTER, purgeAfter)
				.attribute(TenantLifecycleAttributes.RETENTION, retention);
		if (failure != null) {
			builder.attribute(TenantLifecycleAttributes.FAILURE, failure);
		}
		return builder.build();
	}
}

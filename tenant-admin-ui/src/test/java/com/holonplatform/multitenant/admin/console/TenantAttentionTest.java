package com.holonplatform.multitenant.admin.console;

import static org.assertj.core.api.Assertions.assertThat;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleAttributes;

import org.junit.jupiter.api.Test;

/**
 * What an operations row says about a tenant, read from the record alone.
 *
 * <p>The service tests prove which rows the screen gets; this proves what each row claims, which is
 * the part an operator acts on.
 */
class TenantAttentionTest {

	@Test
	void aTenantWithNoNameReadsAsItsId() {
		TenantAttention row = TenantAttention.of(tenant(TenantStatus.SUSPENDED, null));

		assertThat(row.getTenant()).isEqualTo("acme");
		assertThat(row.getTenantId()).isEqualTo("acme");
	}

	@Test
	void anOffboardingSuspensionOffersNoWayBack() {
		TenantAttention row = TenantAttention.of(TenantDetails.builder("acme")
				.status(TenantStatus.SUSPENDED)
				.attribute(TenantLifecycleAttributes.STATE, "SUSPENDING")
				.build());

		assertThat(row.kind()).isEqualTo(TenantAttention.Kind.OFFBOARDING);
		assertThat(row.getWhy()).isEqualTo("Offboarding is under way: SUSPENDING, stage REQUESTED.");
		// Suspending has not started an irreversible step yet, and nothing on this screen resumes it:
		// termination is the only way forward, and that is a decision of its own.
		assertThat(row.next()).isEqualTo(TenantAttention.NextStep.NONE);
	}

	@Test
	void aDeletedTenantWithoutATombstoneSaysSo() {
		TenantAttention row = TenantAttention.of(tenant(TenantStatus.DELETED, "Acme"));

		assertThat(row.kind()).isEqualTo(TenantAttention.Kind.TERMINATED);
		assertThat(row.getWhy()).isEqualTo("Deleted; no tombstone was recorded, so the record cannot say how it "
				+ "was removed.");
		assertThat(row.next()).isEqualTo(TenantAttention.NextStep.NONE);
	}

	@Test
	void anUnreadableRecordIsReportedRatherThanGuessed() {
		TenantAttention row = TenantAttention.of(TenantDetails.builder("acme")
				.status(TenantStatus.SUSPENDED)
				.attribute(TenantLifecycleAttributes.STATE, "NOT_A_STATE")
				.build());

		assertThat(row.getWhy()).startsWith("The recorded lifecycle state could not be read:");
		// No action is offered for a record the console cannot read.
		assertThat(row.next()).isEqualTo(TenantAttention.NextStep.NONE);
		assertThat(row.kind()).isEqualTo(TenantAttention.Kind.SUSPENDED);
	}

	@Test
	void anUnreadableInstantIsReportedRatherThanGuessed() {
		TenantAttention row = TenantAttention.of(TenantDetails.builder("acme")
				.status(TenantStatus.SUSPENDED)
				.attribute(TenantSuspensionAttributes.AT, "yesterday")
				.build());

		assertThat(row.getWhy()).startsWith("The recorded lifecycle state could not be read:");
		assertThat(row.next()).isEqualTo(TenantAttention.NextStep.NONE);
	}

	@Test
	void anOperatingTenantIsNotGivenAnInventedReason() {
		TenantAttention row = TenantAttention.of(tenant(TenantStatus.ACTIVE, "Acme"));

		assertThat(row.kind()).isNull();
		assertThat(row.getWhy()).isEqualTo("The tenant is operating normally.");
		assertThat(row.next()).isEqualTo(TenantAttention.NextStep.NONE);
	}

	private static TenantDetails tenant(TenantStatus status, String name) {
		return TenantDetails.builder("acme").name(name).plan(TenantPlan.FREE).status(status).build();
	}
}

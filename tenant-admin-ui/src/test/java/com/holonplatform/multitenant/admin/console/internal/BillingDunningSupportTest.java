package com.holonplatform.multitenant.admin.console.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import com.holonplatform.multitenant.admin.console.DunningSummary;
import com.holonplatform.multitenant.billing.DunningRecord;
import com.holonplatform.multitenant.billing.dunning.DunningService;
import com.holonplatform.multitenant.billing.dunning.DunningState;

import org.junit.jupiter.api.Test;

/**
 * The adapter between the billing module's dunning service and the console's own record.
 *
 * <p>What matters here is that no billing type leaves the module, and that advancing a case is
 * asked of the platform at this instant - the console never decides what is due.
 */
class BillingDunningSupportTest {

	private static final Instant NOW = Instant.parse("2026-12-18T10:15:00Z");

	private final DunningService dunningService = mock(DunningService.class);

	private final BillingDunningSupport support = new BillingDunningSupport(dunningService);

	private static DunningRecord record() {
		return new DunningRecord("hooli", "inv-hooli-1", DunningState.RETRYING, 1, NOW.plusSeconds(86400), null,
				NOW, NOW, null, null, "payment failed");
	}

	@Test
	void withoutTheServiceThereIsNoDunningPanel() {
		assertThat(new BillingDunningSupport(null).available()).isFalse();
	}

	@Test
	void theCaseIsTheModulesOwnRecord() {
		when(dunningService.findByTenant("hooli")).thenReturn(Optional.of(record()));

		DunningSummary summary = support.dunning("hooli").orElseThrow();

		assertThat(summary.tenantId()).isEqualTo("hooli");
		assertThat(summary.invoiceId()).isEqualTo("inv-hooli-1");
		assertThat(summary.state()).isEqualTo("RETRYING");
		assertThat(summary.attempts()).isEqualTo(1);
		assertThat(summary.nextActionAt()).isEqualTo(NOW.plusSeconds(86400));
		assertThat(summary.lastFailureReason()).isEqualTo("payment failed");
	}

	@Test
	void aTenantWithoutACaseHasNone() {
		when(dunningService.findByTenant("acme")).thenReturn(Optional.empty());

		assertThat(support.dunning("acme")).isEmpty();
	}

	@Test
	void advancingIsAskedOfThePlatformAtThisInstant() {
		when(dunningService.processDueForTenant(eq("hooli"), any(Instant.class))).thenReturn(List.of(record()));

		assertThat(support.processDue("hooli")).singleElement()
				.satisfies(row -> assertThat(row.tenantId()).isEqualTo("hooli"));
		verify(dunningService).processDueForTenant(eq("hooli"), any(Instant.class));
	}

	@Test
	void nothingDueIsAnEmptyAnswerRatherThanAFailure() {
		when(dunningService.processDueForTenant(eq("hooli"), any(Instant.class))).thenReturn(List.of());

		// The screen reports "nothing was due" instead of pretending it retried something.
		assertThat(support.processDue("hooli")).isEmpty();
	}
}

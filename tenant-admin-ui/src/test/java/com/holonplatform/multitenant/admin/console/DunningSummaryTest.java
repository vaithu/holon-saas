package com.holonplatform.multitenant.admin.console;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

/**
 * What the dunning record answers on its own: whether a case is still open, and whether the
 * platform would act on it at a given instant. The screen uses both to say what a button would do
 * rather than to offer one that quietly does nothing.
 */
class DunningSummaryTest {

	private static final Instant NOW = Instant.parse("2026-12-18T10:15:00Z");

	private static DunningSummary caseIn(String state, Instant nextActionAt, Instant graceEndsAt) {
		return new DunningSummary("hooli", "inv-hooli-1", state, 1, nextActionAt, graceEndsAt, NOW, NOW, null, null,
				"payment failed");
	}

	@Test
	void onlyARetryingOrGraceCaseIsStillOpen() {
		assertThat(caseIn("RETRYING", NOW, null).isOpen()).isTrue();
		assertThat(caseIn("GRACE", null, NOW).isOpen()).isTrue();
		assertThat(caseIn("SUSPENDED", null, null).isOpen()).isFalse();
		assertThat(caseIn("RECOVERED", null, null).isOpen()).isFalse();
	}

	@Test
	void aRetryIsDueOnlyOnceItsTimeHasCome() {
		DunningSummary retrying = caseIn("RETRYING", NOW, null);

		assertThat(retrying.isDueAt(NOW)).isTrue();
		assertThat(retrying.isDueAt(NOW.plusSeconds(1))).isTrue();
		assertThat(retrying.isDueAt(NOW.minusSeconds(1))).isFalse();
	}

	@Test
	void aCaseWithNoScheduledActionIsNeverDue() {
		assertThat(caseIn("RETRYING", null, null).isDueAt(NOW)).isFalse();
		assertThat(caseIn("GRACE", null, null).isDueAt(NOW)).isFalse();
		assertThat(caseIn("SUSPENDED", NOW, NOW).isDueAt(NOW)).isFalse();
		assertThat(caseIn("RECOVERED", NOW, NOW).isDueAt(NOW)).isFalse();
	}

	@Test
	void aGracePeriodIsDueOnlyOnceItHasRunOut() {
		DunningSummary grace = caseIn("GRACE", null, NOW);

		assertThat(grace.isDueAt(NOW)).isTrue();
		assertThat(grace.isDueAt(NOW.minusSeconds(1))).isFalse();
	}
}

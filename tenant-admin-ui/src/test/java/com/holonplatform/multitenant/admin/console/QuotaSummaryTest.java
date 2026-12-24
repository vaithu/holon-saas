package com.holonplatform.multitenant.admin.console;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/**
 * The console's own quota record: what a row says about a limit, and what it refuses to say.
 */
class QuotaSummaryTest {

	@Test
	void usageBelowTheLimitIsReportedWithWhatIsLeft() {
		QuotaSummary quota = QuotaSummary.of("max_users", "Maximum number of active users", 12, 50, false, false);

		assertThat(quota.getState()).isEqualTo(QuotaSummary.State.WITHIN_LIMIT);
		assertThat(quota.getDetail()).isEqualTo("12 of 50 used; 38 left.");
		assertThat(quota.getPercentUsed()).isEqualTo(24);
		assertThat(quota.getLabel()).isEqualTo("Maximum number of active users");
	}

	@Test
	void aQuotaAtItsLimitIsReportedAsReached() {
		QuotaSummary quota = QuotaSummary.of("max_users", "Maximum number of active users", 50, 50, false, true);

		assertThat(quota.getState()).isEqualTo(QuotaSummary.State.AT_LIMIT);
		assertThat(quota.getDetail()).isEqualTo("50 of 50 used; the limit is reached.");
		assertThat(quota.getPercentUsed()).isEqualTo(100);
	}

	@Test
	void usageAboveTheLimitSaysByHowMuch() {
		// A lowered limit can leave a tenant above it: the row says so instead of showing a usage
		// that fits.
		QuotaSummary quota = QuotaSummary.of("max_users", null, 12, 10, false, true);

		assertThat(quota.getState()).isEqualTo(QuotaSummary.State.AT_LIMIT);
		assertThat(quota.getDetail()).isEqualTo("12 of 10 used; over the limit by 2.");
		assertThat(quota.getPercentUsed()).isEqualTo(100);
	}

	@Test
	void aUsageAtTheLimitIsReachedEvenWhenTheCallerDoesNotSaySo() {
		QuotaSummary quota = QuotaSummary.of("max_users", null, 10, 10, false, false);

		assertThat(quota.getState()).isEqualTo(QuotaSummary.State.AT_LIMIT);
		// With no description the key is what an operator reads.
		assertThat(quota.getLabel()).isEqualTo("max_users");
	}

	@Test
	void anUnlimitedPlanIsReportedAsUnlimited() {
		QuotaSummary quota = QuotaSummary.of("max_users", "Maximum number of active users", 7, -1, true, false);

		assertThat(quota.getState()).isEqualTo(QuotaSummary.State.UNLIMITED);
		assertThat(quota.getDetail()).isEqualTo("7 used; the plan sets no limit.");
		assertThat(quota.getLimit()).isEqualTo(-1L);
		// Nothing to compare with, so no percentage is invented.
		assertThat(quota.getPercentUsed()).isZero();
	}

	@Test
	void aNegativeUsageIsReadAsZero() {
		QuotaSummary quota = QuotaSummary.of("max_users", null, -5, 10, false, false);

		assertThat(quota.getUsage()).isZero();
		assertThat(quota.getState()).isEqualTo(QuotaSummary.State.WITHIN_LIMIT);
		assertThat(quota.getDetail()).isEqualTo("0 of 10 used; 10 left.");
	}

	@Test
	void aQuotaWithNoConfiguredLimitIsNotReportedAsUnlimited() {
		QuotaSummary quota = QuotaSummary.notConfigured("max_contacts", "Maximum number of CRM contacts", "STARTER");

		assertThat(quota.getState()).isEqualTo(QuotaSummary.State.NOT_CONFIGURED);
		assertThat(quota.getDetail()).isEqualTo("No limit is configured for the STARTER plan.");
		assertThat(quota.getPercentUsed()).isZero();
	}

	@Test
	void anUnreadableQuotaSaysWhy() {
		QuotaSummary quota = QuotaSummary.unreadable("max_contacts", null, "no tenant is bound");

		assertThat(quota.getState()).isEqualTo(QuotaSummary.State.UNREADABLE);
		assertThat(quota.getDetail()).isEqualTo("The quota could not be read: no tenant is bound");
	}

	@Test
	void anUnreadableQuotaWithoutAReasonStillSaysSomething() {
		assertThat(QuotaSummary.unreadable("max_contacts", null, "  ").getDetail())
				.isEqualTo("The quota could not be read: no reason was given");
	}

	@Test
	void aQuotaWithoutAKeyIsRefused() {
		assertThatThrownBy(() -> QuotaSummary.of(null, null, 0, 1, false, false))
				.isInstanceOf(NullPointerException.class);
	}
}

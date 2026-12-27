package com.holonplatform.multitenant.admin.console;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;

import org.junit.jupiter.api.Test;

/**
 * What the refund record answers on its own: whether the gateway confirmed it, and whether it still
 * holds its amount against what can be refunded. A pending or unknown refund may have moved money,
 * so the screen must not show its amount as free.
 */
class PaymentRefundSummaryTest {

	private static final Instant NOW = Instant.parse("2026-12-18T10:15:00Z");

	private static PaymentRefundSummary refundIn(String status) {
		return new PaymentRefundSummary("RFD-inv-1-1", "acme", "inv-1", 1, "sbx_ch_1", null,
				new BigDecimal("10.00"), "USD", status, "duplicate charge", null, null, NOW, null);
	}

	@Test
	void onlyASucceededRefundIsSettled() {
		assertThat(refundIn("SUCCEEDED").isSettled()).isTrue();
		assertThat(refundIn("REQUESTED").isSettled()).isFalse();
		assertThat(refundIn("PENDING").isSettled()).isFalse();
		assertThat(refundIn("UNKNOWN").isSettled()).isFalse();
		assertThat(refundIn("FAILED").isSettled()).isFalse();
	}

	@Test
	void everyRefundButAFailedOneHoldsItsAmount() {
		assertThat(refundIn("SUCCEEDED").reservesAmount()).isTrue();
		assertThat(refundIn("REQUESTED").reservesAmount()).isTrue();
		assertThat(refundIn("PENDING").reservesAmount()).isTrue();
		assertThat(refundIn("UNKNOWN").reservesAmount()).isTrue();
		assertThat(refundIn("FAILED").reservesAmount()).isFalse();
	}
}

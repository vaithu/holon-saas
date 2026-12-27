package com.holonplatform.multitenant.admin.console.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import com.holonplatform.multitenant.admin.console.PaymentMethodForm;
import com.holonplatform.multitenant.admin.console.PaymentRefundSummary;
import com.holonplatform.multitenant.billing.PaymentProfile;
import com.holonplatform.multitenant.billing.PaymentRefund;
import com.holonplatform.multitenant.billing.PaymentRefundStatus;
import com.holonplatform.multitenant.billing.payment.PaymentCollectionService;
import com.holonplatform.multitenant.billing.payment.PaymentMethodType;
import com.holonplatform.multitenant.billing.refund.PaymentRefundService;

import org.junit.jupiter.api.Test;

/**
 * The adapter between the billing module's payment collection and refund services and the
 * console's own records.
 *
 * <p>What matters here is that no billing type leaves the module, that the writes still reach the
 * platform's services with the operator's own words, and that an input the platform would refuse is
 * refused before anything is sent to a provider.
 */
class BillingPaymentOperationsSupportTest {

	private static final Instant NOW = Instant.parse("2026-12-18T10:15:00Z");

	private final PaymentCollectionService paymentCollection = mock(PaymentCollectionService.class);
	private final PaymentRefundService refundService = mock(PaymentRefundService.class);

	private final BillingPaymentOperationsSupport support =
			new BillingPaymentOperationsSupport(paymentCollection, refundService);

	private static PaymentProfile profile(String methodRef, PaymentMethodType type, String last4, Integer month,
			Integer year) {
		return new PaymentProfile("acme", "sandbox", "sbx_cus_1", methodRef, type, last4, month, year, NOW);
	}

	private static PaymentRefund refund() {
		return PaymentRefund.requested(PaymentRefund.refundIdFor("INV-1", 1), "acme", "INV-1", 1, "sbx_ch_1",
				new BigDecimal("10.00"), "USD", "key-1", "duplicate charge", NOW)
				.withAnswer(PaymentRefundStatus.SUCCEEDED, "sbx_re_1", null, "Sandbox refund succeeded",
						NOW.plusSeconds(30));
	}

	@Test
	void withoutEitherServiceTheConsoleOffersNoPaymentOperations() {
		assertThat(new BillingPaymentOperationsSupport(null, refundService).available()).isFalse();
		assertThat(new BillingPaymentOperationsSupport(paymentCollection, null).available()).isFalse();
	}

	@Test
	void aCustomerAndAMethodAreAttachedThroughThePlatformsOwnService() {
		when(paymentCollection.registerCustomer("acme", "ops@acme.example", "Acme Corporation"))
				.thenReturn(profile(null, null, null, null, null));
		when(paymentCollection.attachPaymentMethod("acme", "tok_1", PaymentMethodType.CARD, "4242", 12, 2030))
				.thenReturn(profile("sbx_pm_1", PaymentMethodType.CARD, "4242", 12, 2030));

		assertThat(support.registerCustomer("acme", "ops@acme.example", "Acme Corporation").customerRef())
				.isEqualTo("sbx_cus_1");
		// The token and the display values are trimmed, and a lower-case type name is the platform's
		// own enum: an operator types what the provider gave them, not the platform's spelling.
		assertThat(support.attachPaymentMethod("acme", new PaymentMethodForm("  tok_1  ", "card", " 4242 ", 12, 2030))
				.getMethodLabel()).isEqualTo("Card •••• 4242");
	}

	@Test
	void aMethodNeedsTheTokenATokenizerProduced() {
		assertThatThrownBy(() -> support.attachPaymentMethod("acme",
				new PaymentMethodForm("   ", "CARD", null, null, null)))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("token");
		verifyNoInteractions(paymentCollection);
	}

	@Test
	void aMethodTypeThePlatformDoesNotKnowIsRefusedBeforeAnythingIsSent() {
		assertThatThrownBy(() -> support.attachPaymentMethod("acme",
				new PaymentMethodForm("tok_1", "CRYPTO", null, null, null)))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("CARD");
		verifyNoInteractions(paymentCollection);
	}

	@Test
	void anUnknownExpiryIsSentAsThePlatformsOwnUnknown() {
		when(paymentCollection.attachPaymentMethod("acme", "tok_1", PaymentMethodType.CARD, null, 0, 0))
				.thenReturn(profile("sbx_pm_1", PaymentMethodType.CARD, null, 0, 0));

		// No type given means a card, the commonest method there is.
		assertThat(support.attachPaymentMethod("acme", new PaymentMethodForm("tok_1", null, "  ", null, null))
				.hasMethod()).isTrue();
		verify(paymentCollection).attachPaymentMethod("acme", "tok_1", PaymentMethodType.CARD, null, 0, 0);
	}

	@Test
	void theRefundsOfAnInvoiceAreTheModulesOwn() {
		when(refundService.findByInvoiceId("acme", "INV-1")).thenReturn(List.of(refund()));
		when(refundService.refundableAmount("acme", "INV-1")).thenReturn(Optional.of(new BigDecimal("39.00")));

		assertThat(support.refunds("acme", "INV-1")).singleElement().satisfies(row -> {
			assertThat(row.refundId()).isEqualTo("RFD-INV-1-1");
			assertThat(row.status()).isEqualTo("SUCCEEDED");
			assertThat(row.isSettled()).isTrue();
			assertThat(row.reservesAmount()).isTrue();
		});
		assertThat(support.refundableAmount("acme", "INV-1")).contains(new BigDecimal("39.00"));
	}

	@Test
	void aRefundIsAskedForWithTheKeyAndTheReasonItWasGiven() {
		when(refundService.refund("acme", "INV-1", new BigDecimal("10.00"), "key-1", "duplicate charge"))
				.thenReturn(refund());

		PaymentRefundSummary refund = support.refund("acme", "INV-1", new BigDecimal("10.00"), "key-1",
				"duplicate charge");

		assertThat(refund.providerRefundRef()).isEqualTo("sbx_re_1");
		assertThat(refund.reason()).isEqualTo("duplicate charge");
		// The key is what turns a retried click into a replay, so it has to arrive unchanged.
		verify(refundService).refund("acme", "INV-1", new BigDecimal("10.00"), "key-1", "duplicate charge");
	}
}

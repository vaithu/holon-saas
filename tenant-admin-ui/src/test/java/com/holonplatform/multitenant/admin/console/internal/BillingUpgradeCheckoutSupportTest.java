package com.holonplatform.multitenant.admin.console.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.admin.console.PaymentAttemptSummary;
import com.holonplatform.multitenant.admin.console.PlanUpgradeSummary;
import com.holonplatform.multitenant.admin.console.UpgradeCheckoutOutcome;
import com.holonplatform.multitenant.admin.console.UpgradePreview;
import com.holonplatform.multitenant.billing.Invoice;
import com.holonplatform.multitenant.billing.InvoiceLineItem;
import com.holonplatform.multitenant.billing.InvoiceStatus;
import com.holonplatform.multitenant.billing.PaymentProfile;
import com.holonplatform.multitenant.billing.PaymentReceipt;
import com.holonplatform.multitenant.billing.PlanUpgrade;
import com.holonplatform.multitenant.billing.checkout.PlanUpgradeCheckoutService;
import com.holonplatform.multitenant.billing.checkout.UpgradeQuote;
import com.holonplatform.multitenant.billing.internal.InvoiceLineItemDatastoreHelper;
import com.holonplatform.multitenant.billing.payment.PaymentAttemptOutcome;
import com.holonplatform.multitenant.billing.payment.PaymentAttemptResult;
import com.holonplatform.multitenant.billing.payment.PaymentCollectionService;
import com.holonplatform.multitenant.billing.payment.PaymentMethodType;
import com.holonplatform.multitenant.billing.proration.ProrationResult;
import com.holonplatform.multitenant.billing.receipt.PaymentReceiptService;

import org.junit.jupiter.api.Test;

/**
 * The adapter between the billing module's checkout, payment and receipts and the console's own
 * records.
 *
 * <p>What matters here is that no billing type leaves the module, that the two writes still reach
 * the platform's services, and that only a verified payment is reported as paid.
 */
class BillingUpgradeCheckoutSupportTest {

	private static final Instant NOW = Instant.parse("2026-12-18T10:15:00Z");

	private final PlanUpgradeCheckoutService checkoutService = mock(PlanUpgradeCheckoutService.class);
	private final PaymentCollectionService paymentCollection = mock(PaymentCollectionService.class);
	private final PaymentReceiptService receiptService = mock(PaymentReceiptService.class);
	private final InvoiceLineItemDatastoreHelper lineItemHelper = mock(InvoiceLineItemDatastoreHelper.class);

	private final BillingUpgradeCheckoutSupport support =
			new BillingUpgradeCheckoutSupport(checkoutService, paymentCollection, receiptService, lineItemHelper);

	private static ProrationResult proration() {
		return new ProrationResult("acme", TenantPlan.STARTER, TenantPlan.PROFESSIONAL, new BigDecimal("29.00"),
				new BigDecimal("149.00"), new BigDecimal("12.08"), new BigDecimal("62.08"), new BigDecimal("50.00"),
				"USD", NOW.minusSeconds(86400 * 17), NOW.plusSeconds(86400 * 13), NOW, RoundingMode.HALF_UP);
	}

	private static Invoice invoice() {
		return Invoice.builder("INV-000001", "acme").amountDue(new BigDecimal("50.00")).currency("USD")
				.status(InvoiceStatus.OPEN).issuedAt(NOW).externalRef("upgrade:acme:1:2:PROFESSIONAL").build();
	}

	@Test
	void aStartedCheckoutIsTranslatedAndThePlanIsNotSwitchedHere() {
		PlanUpgrade pending = PlanUpgrade.pending("INV-000001", "acme", TenantPlan.STARTER, TenantPlan.PROFESSIONAL,
				new BigDecimal("50.00"), "USD", NOW);
		when(checkoutService.start("acme", TenantPlan.PROFESSIONAL))
				.thenReturn(new PlanUpgradeCheckoutService.UpgradeCheckout(pending, invoice(), proration()));

		UpgradeCheckoutOutcome outcome = support.start("acme", TenantPlan.PROFESSIONAL);

		assertThat(outcome.upgrade().invoiceId()).isEqualTo("INV-000001");
		assertThat(outcome.upgrade().status()).isEqualTo("PENDING");
		assertThat(outcome.upgrade().isPending()).isTrue();
		assertThat(outcome.invoice().invoiceId()).isEqualTo("INV-000001");
		assertThat(outcome.invoice().status()).isEqualTo("OPEN");
		assertThat(outcome.proration().netDue()).isEqualByComparingTo("50.00");
	}

	@Test
	void aQuoteCarriesThePlatformsRefusal() {
		UpgradeQuote refused = new UpgradeQuote("acme", TenantPlan.PROFESSIONAL, TenantPlan.STARTER, "ACTIVE", NOW,
				NOW.plusSeconds(86400), NOW, new BigDecimal("149.00"), new BigDecimal("29.00"),
				new BigDecimal("62.08"), new BigDecimal("12.08"), new BigDecimal("-50.00"), "USD", false,
				"The checkout only sells upgrades; use the immediate plan change instead.");
		when(checkoutService.quote("acme", TenantPlan.STARTER)).thenReturn(Optional.of(refused));

		UpgradePreview preview = support.preview("acme", TenantPlan.STARTER).orElseThrow();

		assertThat(preview.payable()).isFalse();
		assertThat(preview.refusal()).contains("immediate plan change");
		assertThat(preview.proration().netDue()).isEqualByComparingTo("-50.00");
	}

	@Test
	void onlyAVerifiedPaymentIsReportedAsPaid() {
		when(paymentCollection.payInvoice("acme", "INV-000001", null)).thenReturn(
				new PaymentAttemptResult(PaymentAttemptOutcome.SETTLED, "INV-000001", "sbx_ch_1", "settled"));
		when(paymentCollection.payInvoice("acme", "INV-000002", null)).thenReturn(
				new PaymentAttemptResult(PaymentAttemptOutcome.DECLINED, "INV-000002", null, "card_declined"));

		PaymentAttemptSummary settled = support.pay("acme", "INV-000001");
		PaymentAttemptSummary declined = support.pay("acme", "INV-000002");

		assertThat(settled.isPaid()).isTrue();
		assertThat(settled.providerChargeRef()).isEqualTo("sbx_ch_1");
		assertThat(declined.isPaid()).isFalse();
		assertThat(declined.outcome()).isEqualTo("DECLINED");
		assertThat(declined.message()).isEqualTo("card_declined");
	}

	@Test
	void withoutAPaymentCollectionServiceNothingIsChargedAndNothingIsPaid() {
		BillingUpgradeCheckoutSupport withoutPayments =
				new BillingUpgradeCheckoutSupport(checkoutService, null, receiptService, lineItemHelper);

		assertThat(withoutPayments.paymentGatewayConfigured()).isFalse();
		assertThat(withoutPayments.paymentProfile("acme")).isEmpty();
		PaymentAttemptSummary attempt = withoutPayments.pay("acme", "INV-000001");
		assertThat(attempt.isPaid()).isFalse();
		assertThat(attempt.outcome()).isEqualTo("NOT_CONFIGURED");
	}

	@Test
	void thePaymentMethodIsShownWithoutItsProviderReference() {
		when(paymentCollection.isPaymentGatewayConfigured()).thenReturn(true);
		when(paymentCollection.findProfile("acme")).thenReturn(Optional.of(new PaymentProfile("acme", "sandbox",
				"sbx_cus_1", "sbx_pm_1", PaymentMethodType.CARD, "4242", 12, 2030, NOW)));

		assertThat(support.paymentGatewayConfigured()).isTrue();
		assertThat(support.paymentProfile("acme").orElseThrow().getMethodLabel()).isEqualTo("Card •••• 4242");
	}

	@Test
	void theReceiptDocumentIsStandaloneHtmlWithEveryValueEscaped() {
		when(receiptService.findByInvoiceId("acme", "INV-000001"))
				.thenReturn(Optional.of(new PaymentReceipt("RCP-INV-000001", "acme", "INV-000001",
						new BigDecimal("50.00"), "USD", NOW, NOW, "sandbox", "sbx_ch_1",
						"Plan upgrade from STARTER to PROFESSIONAL <script>alert(1)</script>")));
		when(lineItemHelper.findByInvoiceId("acme", "INV-000001")).thenReturn(List.of(
				new InvoiceLineItem("INV-000001-L1", "INV-000001", "acme", 1, "Upgrade to PROFESSIONAL", null, null,
						null, new BigDecimal("62.08"), new BigDecimal("0.00"), "USD", NOW),
				new InvoiceLineItem("INV-000001-L2", "INV-000001", "acme", 2, "Unused STARTER plan", null, null, null,
						new BigDecimal("-12.08"), new BigDecimal("0.00"), "USD", NOW)));

		UpgradeCheckoutSupport.ReceiptDocument document = support.receiptDocument("acme", "INV-000001");

		assertThat(document.fileName()).isEqualTo("RCP-INV-000001.html");
		assertThat(document.contentType()).startsWith("text/html");
		String html = new String(document.content(), StandardCharsets.UTF_8);
		assertThat(html).contains("<!DOCTYPE html>").contains("RCP-INV-000001").contains("50.00 USD")
				.contains("sbx_ch_1").contains("Upgrade to PROFESSIONAL").contains("Total paid");
		// Data from the database is text, never markup.
		assertThat(html).doesNotContain("<script>").contains("&lt;script&gt;");
		// No application stylesheet or script is referenced: the file stands on its own.
		assertThat(html).doesNotContain("<script");
	}

	@Test
	void anInvoiceWithoutAReceiptHasNoDocument() {
		when(receiptService.findByInvoiceId("acme", "INV-000002")).thenReturn(Optional.empty());

		assertThat(support.receipt("acme", "INV-000002")).isEmpty();
		assertThatThrownBy(() -> support.receiptDocument("acme", "INV-000002"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("No receipt");
	}

	@Test
	void thePendingUpgradeIsTheModulesOwn() {
		when(checkoutService.pendingUpgrade("acme")).thenReturn(Optional.of(PlanUpgrade.pending("INV-000001", "acme",
				TenantPlan.STARTER, TenantPlan.PROFESSIONAL, new BigDecimal("50.00"), "USD", NOW)));

		PlanUpgradeSummary pending = support.pendingUpgrade("acme").orElseThrow();

		assertThat(pending.isPending()).isTrue();
		assertThat(pending.toPlan()).isEqualTo(TenantPlan.PROFESSIONAL);
		verify(checkoutService).pendingUpgrade("acme");
	}
}

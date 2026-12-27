package com.holonplatform.multitenant.billing.refund;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.billing.Invoice;
import com.holonplatform.multitenant.billing.InvoiceStatus;
import com.holonplatform.multitenant.billing.PaymentReceipt;
import com.holonplatform.multitenant.billing.PaymentRefund;
import com.holonplatform.multitenant.billing.PaymentRefundStatus;
import com.holonplatform.multitenant.billing.TenantBillingException;
import com.holonplatform.multitenant.billing.internal.InvoiceDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.PaymentReceiptDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.PaymentRefundDatastoreHelper;
import com.holonplatform.multitenant.billing.payment.PaymentCollectionService;
import com.holonplatform.multitenant.billing.payment.RefundResult;
import com.holonplatform.multitenant.billing.payment.RefundStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Recorded refunds: what they refuse, what they reserve, and what the gateway's answer becomes.
 */
class PaymentRefundServiceTest {

    private static final String TENANT = "acme";
    private static final String INVOICE = "INV-000001";
    private static final String CHARGE = "ch_1";

    private final PaymentRefundDatastoreHelper refunds = mock(PaymentRefundDatastoreHelper.class);
    private final InvoiceDatastoreHelper invoices = mock(InvoiceDatastoreHelper.class);
    private final PaymentReceiptDatastoreHelper receipts = mock(PaymentReceiptDatastoreHelper.class);
    private final PaymentCollectionService payments = mock(PaymentCollectionService.class);

    private PaymentRefundService service;

    @BeforeEach
    void bindTenant() {
        TenantContext.set(TenantDetails.builder(TENANT).plan(TenantPlan.PROFESSIONAL).status(TenantStatus.ACTIVE)
                .build());
        service = new PaymentRefundService(refunds, invoices, receipts, payments, null);
        when(refunds.findByIdempotencyKey(eq(TENANT), anyString())).thenReturn(Optional.empty());
        when(refunds.countByInvoiceId(TENANT, INVOICE)).thenReturn(0L);
        when(refunds.findByInvoiceId(TENANT, INVOICE)).thenReturn(List.of());
        when(refunds.insert(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(refunds.complete(any(), any(), any(), any(), any(), any())).thenReturn(1L);
        when(payments.isPaymentGatewayConfigured()).thenReturn(true);
    }

    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    private void withPaidInvoice(String amount) {
        Invoice invoice = Invoice.builder(INVOICE, TENANT).amountDue(new BigDecimal(amount)).currency("USD")
                .status(InvoiceStatus.PAID).issuedAt(Instant.parse("2026-12-01T00:00:00Z"))
                .paidAt(Instant.parse("2026-12-02T09:00:00Z")).externalRef("in_1").build();
        when(invoices.findById(INVOICE)).thenReturn(Optional.of(invoice));
    }

    private void withReceipt(String amount, String chargeRef) {
        PaymentReceipt receipt = new PaymentReceipt(PaymentReceipt.receiptIdFor(INVOICE), TENANT, INVOICE,
                new BigDecimal(amount), "USD", Instant.parse("2026-12-02T09:00:00Z"), Instant.now(), "sandbox",
                chargeRef, "Invoice " + INVOICE);
        when(receipts.findByInvoiceId(TENANT, INVOICE)).thenReturn(Optional.of(receipt));
    }

    private static PaymentRefund stored(String id, int sequence, String amount, PaymentRefundStatus status) {
        return new PaymentRefund(id, TENANT, INVOICE, sequence, CHARGE, "re_" + sequence, new BigDecimal(amount),
                "USD", status, null, null, null, "key-" + sequence, Instant.now(), Instant.now());
    }

    // ── the happy path ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("a refund is recorded before the gateway is called and completed with its answer")
    void refund_recordsTheGatewayAnswer() {
        withPaidInvoice("100.00");
        withReceipt("100.00", CHARGE);
        when(payments.refund(eq(TENANT), eq(CHARGE), any(), eq("USD"), eq("key-1"), eq("duplicate charge")))
                .thenReturn(new RefundResult(RefundStatus.SUCCEEDED, "re_1", new BigDecimal("40.00"), "USD", null,
                        null, Instant.parse("2026-12-20T10:00:00Z")));

        PaymentRefund refund = service.refund(TENANT, INVOICE, new BigDecimal("40.00"), "key-1", "duplicate charge");

        assertThat(refund.refundId()).isEqualTo("RFD-INV-000001-1");
        assertThat(refund.sequence()).isEqualTo(1);
        assertThat(refund.status()).isEqualTo(PaymentRefundStatus.SUCCEEDED);
        assertThat(refund.providerRefundRef()).isEqualTo("re_1");
        assertThat(refund.providerChargeRef()).isEqualTo(CHARGE);
        assertThat(refund.amount()).isEqualByComparingTo("40.00");
        assertThat(refund.currency()).isEqualTo("USD");
        assertThat(refund.reason()).isEqualTo("duplicate charge");
        assertThat(refund.processedAt()).isEqualTo(Instant.parse("2026-12-20T10:00:00Z"));
        // The request was written before the gateway was asked, so a process that stops between the
        // two leaves the intent behind rather than a silent gap.
        verify(refunds).insert(any());
        verify(refunds).complete(any(), eq(PaymentRefundStatus.SUCCEEDED), eq("re_1"), any(), any(), any());
    }

    @Test
    @DisplayName("a failed refund is recorded as failed and releases its amount")
    void refund_recordsAFailure() {
        withPaidInvoice("100.00");
        withReceipt("100.00", CHARGE);
        when(payments.refund(eq(TENANT), eq(CHARGE), any(), eq("USD"), anyString(), any()))
                .thenReturn(new RefundResult(RefundStatus.FAILED, null, new BigDecimal("40.00"), "USD",
                        "charge_already_refunded", "The charge was already refunded", Instant.now()));

        PaymentRefund refund = service.refund(TENANT, INVOICE, new BigDecimal("40.00"), "key-1", null);

        assertThat(refund.status()).isEqualTo(PaymentRefundStatus.FAILED);
        assertThat(refund.failureCode()).isEqualTo("charge_already_refunded");
        // Nothing was returned, so the whole payment can still be refunded.
        assertThat(service.refundableAmount(TENANT, INVOICE)).contains(new BigDecimal("100.00"));
    }

    @Test
    @DisplayName("an unknown answer stays reserved: the money may have moved")
    void refund_reservesAnUnknownAnswer() {
        withPaidInvoice("100.00");
        withReceipt("100.00", CHARGE);
        when(refunds.findByInvoiceId(TENANT, INVOICE))
                .thenReturn(List.of(stored("RFD-INV-000001-1", 1, "60.00", PaymentRefundStatus.UNKNOWN)));

        assertThat(service.refundableAmount(TENANT, INVOICE)).contains(new BigDecimal("40.00"));
        assertThatThrownBy(() -> service.refund(TENANT, INVOICE, new BigDecimal("50.00"), "key-2", null))
                .isInstanceOf(TenantBillingException.class)
                .hasMessageContaining("still refundable");
        verify(payments, never()).refund(anyString(), anyString(), any(), anyString(), anyString(), any());
    }

    // ── what is refused ───────────────────────────────────────────────────────

    @Test
    @DisplayName("a refund beyond what is still refundable is refused")
    void refund_refusesMoreThanWasPaid() {
        withPaidInvoice("100.00");
        withReceipt("100.00", CHARGE);
        when(refunds.findByInvoiceId(TENANT, INVOICE))
                .thenReturn(List.of(stored("RFD-INV-000001-1", 1, "60.00", PaymentRefundStatus.SUCCEEDED)));

        assertThatThrownBy(() -> service.refund(TENANT, INVOICE, new BigDecimal("50.00"), "key-2", null))
                .isInstanceOf(TenantBillingException.class)
                .hasMessageContaining("exceeds what is still refundable")
                .hasMessageContaining("40.00");
        verify(refunds, never()).insert(any());
    }

    @Test
    @DisplayName("an unpaid invoice, a missing receipt and a receipt without a charge cannot be refunded")
    void refund_refusesWhatHasNoPayment() {
        Invoice open = Invoice.builder(INVOICE, TENANT).amountDue(new BigDecimal("100.00")).currency("USD")
                .status(InvoiceStatus.OPEN).issuedAt(Instant.now()).externalRef("in_1").build();
        when(invoices.findById(INVOICE)).thenReturn(Optional.of(open));
        when(receipts.findByInvoiceId(TENANT, INVOICE)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.refund(TENANT, INVOICE, new BigDecimal("10.00"), "key-1", null))
                .isInstanceOf(TenantBillingException.class)
                .hasMessageContaining("only a settled invoice");

        withPaidInvoice("100.00");
        assertThatThrownBy(() -> service.refund(TENANT, INVOICE, new BigDecimal("10.00"), "key-1", null))
                .isInstanceOf(TenantBillingException.class)
                .hasMessageContaining("No receipt was issued");

        // Settled outside the platform: the seeded invoices of an external billing system look
        // like this, and there is no provider charge to hand back to.
        withReceipt("100.00", null);
        assertThatThrownBy(() -> service.refund(TENANT, INVOICE, new BigDecimal("10.00"), "key-1", null))
                .isInstanceOf(TenantBillingException.class)
                .hasMessageContaining("no charge to refund");
        verify(payments, never()).refund(anyString(), anyString(), any(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("without a gateway nothing is refunded")
    void refund_refusesWithoutAGateway() {
        withPaidInvoice("100.00");
        withReceipt("100.00", CHARGE);
        when(payments.isPaymentGatewayConfigured()).thenReturn(false);

        assertThatThrownBy(() -> service.refund(TENANT, INVOICE, new BigDecimal("10.00"), "key-1", null))
                .isInstanceOf(TenantBillingException.class)
                .hasMessageContaining("No payment gateway");
        verify(refunds, never()).insert(any());
    }

    @Test
    @DisplayName("an amount that is not positive, or carries more than two decimals, is refused")
    void refund_refusesAnImpossibleAmount() {
        assertThatThrownBy(() -> service.refund(TENANT, INVOICE, BigDecimal.ZERO, "key-1", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must be positive");
        assertThatThrownBy(() -> service.refund(TENANT, INVOICE, new BigDecimal("-5.00"), "key-1", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.refund(TENANT, INVOICE, new BigDecimal("10.005"), "key-1", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("two decimals");
        assertThatThrownBy(() -> service.refund(TENANT, INVOICE, new BigDecimal("10.00"), "  ", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("idempotencyKey");
    }

    @Test
    @DisplayName("another tenant's invoice is never refunded")
    void refund_refusesAnotherTenantsInvoice() {
        Invoice foreign = Invoice.builder(INVOICE, "globex").amountDue(new BigDecimal("100.00")).currency("USD")
                .status(InvoiceStatus.PAID).issuedAt(Instant.now()).paidAt(Instant.now()).externalRef("in_1")
                .build();
        when(invoices.findById(INVOICE)).thenReturn(Optional.of(foreign));

        assertThatThrownBy(() -> service.refund(TENANT, INVOICE, new BigDecimal("10.00"), "key-1", null))
                .isInstanceOf(TenantBillingException.class)
                .hasMessageContaining("another tenant");
    }

    // ── idempotency ───────────────────────────────────────────────────────────

    @Test
    @DisplayName("replaying an idempotency key returns the recorded refund and never asks the gateway twice")
    void refund_isIdempotent() {
        PaymentRefund earlier = stored("RFD-INV-000001-1", 1, "40.00", PaymentRefundStatus.SUCCEEDED);
        when(refunds.findByIdempotencyKey(TENANT, "key-1")).thenReturn(Optional.of(earlier));

        PaymentRefund refund = service.refund(TENANT, INVOICE, new BigDecimal("40.00"), "key-1", null);

        assertThat(refund).isSameAs(earlier);
        verify(payments, never()).refund(anyString(), anyString(), any(), anyString(), anyString(), any());
        verify(refunds, never()).insert(any());
    }

    // ── reading ───────────────────────────────────────────────────────────────

    @Test
    @DisplayName("what was refunded and what can still be refunded are read from the records")
    void reads_answerFromTheRecords() {
        withReceipt("100.00", CHARGE);
        when(refunds.findByInvoiceId(TENANT, INVOICE)).thenReturn(List.of(
                stored("RFD-INV-000001-1", 1, "30.00", PaymentRefundStatus.SUCCEEDED),
                stored("RFD-INV-000001-2", 2, "20.00", PaymentRefundStatus.FAILED),
                stored("RFD-INV-000001-3", 3, "10.00", PaymentRefundStatus.PENDING)));

        assertThat(service.refundedAmount(TENANT, INVOICE)).isEqualByComparingTo("30.00");
        // The failed one released its amount; the pending one still holds it.
        assertThat(service.reservedAmount(TENANT, INVOICE)).isEqualByComparingTo("40.00");
        assertThat(service.refundableAmount(TENANT, INVOICE)).contains(new BigDecimal("60.00"));
    }

    @Test
    @DisplayName("an invoice settled without a provider charge has no refundable amount")
    void refundableAmount_isEmptyWithoutACharge() {
        withReceipt("100.00", null);

        assertThat(service.refundableAmount(TENANT, INVOICE)).isEmpty();
    }
}

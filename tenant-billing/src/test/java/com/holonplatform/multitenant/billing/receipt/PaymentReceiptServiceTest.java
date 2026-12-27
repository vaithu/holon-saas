package com.holonplatform.multitenant.billing.receipt;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.billing.Invoice;
import com.holonplatform.multitenant.billing.InvoiceStatus;
import com.holonplatform.multitenant.billing.PaymentReceipt;
import com.holonplatform.multitenant.billing.TenantBillingException;
import com.holonplatform.multitenant.billing.internal.PaymentReceiptDatastoreHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Issuing receipts: idempotent, tenant-scoped, and written from what the invoice says.
 */
class PaymentReceiptServiceTest {

    private static final Instant PAID_AT = Instant.parse("2026-12-18T10:15:00Z");

    private final PaymentReceiptDatastoreHelper helper = mock(PaymentReceiptDatastoreHelper.class);
    private final PaymentReceiptService service = new PaymentReceiptService(helper);

    @BeforeEach
    void bindTenant() {
        TenantContext.set(TenantDetails.builder("acme").plan(TenantPlan.STARTER).status(TenantStatus.ACTIVE)
                .build());
    }

    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    private static Invoice paidInvoice(String tenantId) {
        return Invoice.builder("INV-000001", tenantId).amountDue(new BigDecimal("60.00")).currency("USD")
                .status(InvoiceStatus.PAID).issuedAt(PAID_AT.minusSeconds(3600)).paidAt(PAID_AT).build();
    }

    @Test
    @DisplayName("a receipt is issued from the invoice, with a derived id")
    void issue_writesTheReceipt() {
        when(helper.findById("RCP-INV-000001")).thenReturn(Optional.empty());
        when(helper.insert(any())).thenAnswer(invocation -> invocation.getArgument(0));

        PaymentReceipt receipt = service.issue("acme", paidInvoice("acme"), PAID_AT, "sandbox", "sbx_ch_1",
                "Invoice INV-000001");

        assertThat(receipt.receiptId()).isEqualTo("RCP-INV-000001");
        assertThat(receipt.invoiceId()).isEqualTo("INV-000001");
        assertThat(receipt.amount()).isEqualByComparingTo("60.00");
        assertThat(receipt.currency()).isEqualTo("USD");
        assertThat(receipt.paidAt()).isEqualTo(PAID_AT);
        assertThat(receipt.providerId()).isEqualTo("sandbox");
        assertThat(receipt.providerChargeRef()).isEqualTo("sbx_ch_1");
    }

    @Test
    @DisplayName("a second confirmation of the same payment returns the stored receipt")
    void issue_isIdempotent() {
        PaymentReceipt stored = new PaymentReceipt("RCP-INV-000001", "acme", "INV-000001", new BigDecimal("60.00"),
                "USD", PAID_AT, PAID_AT, "sandbox", "sbx_ch_1", "Invoice INV-000001");
        when(helper.findById("RCP-INV-000001")).thenReturn(Optional.of(stored));

        PaymentReceipt receipt = service.issue("acme", paidInvoice("acme"), PAID_AT, "sandbox", "sbx_ch_1",
                "Invoice INV-000001");

        assertThat(receipt).isSameAs(stored);
        verify(helper, never()).insert(any());
    }

    @Test
    @DisplayName("an invoice of another tenant is never receipted")
    void issue_refusesAnotherTenantsInvoice() {
        assertThatThrownBy(() -> service.issue("acme", paidInvoice("globex"), PAID_AT, null, null, "Invoice"))
                .isInstanceOf(TenantBillingException.class)
                .hasMessageContaining("another tenant");
        verify(helper, never()).insert(any());
    }

    @Test
    @DisplayName("a receipt says what was paid for, so a blank description is refused")
    void issue_requiresADescription() {
        assertThatThrownBy(() -> service.issue("acme", paidInvoice("acme"), PAID_AT, null, null, "  "))
                .isInstanceOf(IllegalArgumentException.class);
        verify(helper, never()).insert(any());
    }
}

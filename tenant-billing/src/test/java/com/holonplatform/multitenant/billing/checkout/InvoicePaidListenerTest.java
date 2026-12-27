package com.holonplatform.multitenant.billing.checkout;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.billing.Invoice;
import com.holonplatform.multitenant.billing.InvoiceStatus;
import com.holonplatform.multitenant.billing.PaymentProfile;
import com.holonplatform.multitenant.billing.PaymentReceipt;
import com.holonplatform.multitenant.billing.PlanUpgrade;
import com.holonplatform.multitenant.billing.event.InvoicePaidEvent;
import com.holonplatform.multitenant.billing.internal.InvoiceDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.PaymentProfileDatastoreHelper;
import com.holonplatform.multitenant.billing.receipt.PaymentReceiptService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * What a paid invoice triggers: the pending upgrade is applied and a receipt is issued - and a
 * failure of either leaves the payment alone.
 */
class InvoicePaidListenerTest {

    private static final Instant PAID_AT = Instant.parse("2026-12-18T10:15:00Z");

    private final TenantDetailsLoader loader = mock(TenantDetailsLoader.class);
    private final PlanUpgradeCheckoutService checkout = mock(PlanUpgradeCheckoutService.class);
    private final PaymentReceiptService receipts = mock(PaymentReceiptService.class);
    private final InvoiceDatastoreHelper invoices = mock(InvoiceDatastoreHelper.class);
    private final PaymentProfileDatastoreHelper profiles = mock(PaymentProfileDatastoreHelper.class);

    private final InvoicePaidListener listener =
            new InvoicePaidListener(loader, checkout, receipts, invoices, profiles, null);

    private static TenantDetails tenant() {
        return TenantDetails.builder("acme").plan(TenantPlan.STARTER).status(TenantStatus.ACTIVE).build();
    }

    private static Invoice invoice(String tenantId) {
        return Invoice.builder("INV-000001", tenantId).amountDue(new BigDecimal("60.00")).currency("USD")
                .status(InvoiceStatus.PAID).issuedAt(PAID_AT.minusSeconds(3600)).paidAt(PAID_AT).build();
    }

    private static InvoicePaidEvent event(String chargeRef) {
        return new InvoicePaidEvent(new Object(), "acme", "INV-000001", PAID_AT, chargeRef);
    }

    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("an upgrade invoice is applied and receipted as a plan upgrade")
    void paidUpgradeInvoice_appliesTheUpgradeAndIssuesTheReceipt() {
        when(loader.load("acme")).thenReturn(tenant());
        when(invoices.findById("INV-000001")).thenReturn(Optional.of(invoice("acme")));
        when(profiles.findByTenantId("acme")).thenReturn(Optional.of(new PaymentProfile("acme", "sandbox",
                "sbx_cus_1", "sbx_pm_1", null, "4242", 12, 2030, PAID_AT)));
        PlanUpgrade applied = PlanUpgrade.pending("INV-000001", "acme", TenantPlan.STARTER, TenantPlan.PROFESSIONAL,
                new BigDecimal("60.00"), "USD", PAID_AT).applied(PAID_AT);
        when(checkout.applyPending("acme", "INV-000001")).thenReturn(Optional.of(applied));
        when(receipts.issue(anyString(), any(), any(), any(), any(), any()))
                .thenAnswer(invocation -> new PaymentReceipt("RCP-INV-000001", "acme", "INV-000001",
                        new BigDecimal("60.00"), "USD", PAID_AT, PAID_AT, invocation.getArgument(3),
                        invocation.getArgument(4), invocation.getArgument(5)));

        listener.onApplicationEvent(event("sbx_ch_1"));

        verify(checkout).applyPending("acme", "INV-000001");
        ArgumentCaptor<String> description = ArgumentCaptor.forClass(String.class);
        verify(receipts).issue(eq("acme"), any(), eq(PAID_AT), eq("sandbox"), eq("sbx_ch_1"),
                description.capture());
        assertThat(description.getValue()).contains("Plan upgrade from STARTER to PROFESSIONAL");
    }

    @Test
    @DisplayName("an ordinary invoice is receipted without touching the plan")
    void paidOrdinaryInvoice_issuesTheReceiptOnly() {
        when(loader.load("acme")).thenReturn(tenant());
        when(invoices.findById("INV-000001")).thenReturn(Optional.of(invoice("acme")));
        when(checkout.applyPending("acme", "INV-000001")).thenReturn(Optional.empty());
        when(receipts.issue(anyString(), any(), any(), any(), any(), any()))
                .thenAnswer(invocation -> new PaymentReceipt("RCP-INV-000001", "acme", "INV-000001",
                        new BigDecimal("60.00"), "USD", PAID_AT, PAID_AT, null, null, invocation.getArgument(5)));

        listener.onApplicationEvent(event(null));

        ArgumentCaptor<String> description = ArgumentCaptor.forClass(String.class);
        verify(receipts).issue(eq("acme"), any(), eq(PAID_AT), eq(null), eq(null), description.capture());
        assertThat(description.getValue()).isEqualTo("Invoice INV-000001");
        // No charge reference means no gateway charged anything: no provider is named.
        verify(profiles, never()).findByTenantId(anyString());
    }

    @Test
    @DisplayName("a tenant that cannot be loaded changes nothing - the payment stands")
    void unknownTenant_appliesNothing() {
        when(loader.load("acme")).thenThrow(new IllegalStateException("no such tenant"));

        listener.onApplicationEvent(event("sbx_ch_1"));

        verify(checkout, never()).applyPending(anyString(), anyString());
        verify(receipts, never()).issue(anyString(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("a failure while applying leaves the upgrade pending and writes no receipt")
    void failureApplying_writesNoReceipt() {
        when(loader.load("acme")).thenReturn(tenant());
        when(invoices.findById("INV-000001")).thenReturn(Optional.of(invoice("acme")));
        when(checkout.applyPending("acme", "INV-000001")).thenThrow(new IllegalStateException("plan change refused"));

        listener.onApplicationEvent(event("sbx_ch_1"));

        verify(receipts, never()).issue(anyString(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("an invoice of another tenant is not applied or receipted")
    void foreignInvoice_isRefused() {
        when(loader.load("acme")).thenReturn(tenant());
        when(invoices.findById("INV-000001")).thenReturn(Optional.of(invoice("globex")));

        listener.onApplicationEvent(event("sbx_ch_1"));

        verify(checkout, never()).applyPending(anyString(), anyString());
        verify(receipts, never()).issue(anyString(), any(), any(), any(), any(), any());
    }
}

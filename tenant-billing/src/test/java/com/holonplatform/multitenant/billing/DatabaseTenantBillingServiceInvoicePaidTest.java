package com.holonplatform.multitenant.billing;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.billing.event.InvoicePaidEvent;
import com.holonplatform.multitenant.billing.internal.DatabaseTenantBillingService;
import com.holonplatform.multitenant.billing.internal.InvoiceDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.SubscriptionDatastoreHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Settling an invoice announces it: one {@link InvoicePaidEvent} per transition, carrying the
 * provider charge reference, and none for a replay.
 */
class DatabaseTenantBillingServiceInvoicePaidTest {

    private static final Instant PAID_AT = Instant.parse("2026-12-18T10:15:00Z");

    private final SubscriptionDatastoreHelper subscriptions = mock(SubscriptionDatastoreHelper.class);
    private final InvoiceDatastoreHelper invoices = mock(InvoiceDatastoreHelper.class);
    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    private final DatabaseTenantBillingService service =
            new DatabaseTenantBillingService(subscriptions, invoices, publisher);

    @BeforeEach
    void bindTenant() {
        TenantContext.set(TenantDetails.builder("acme").plan(TenantPlan.STARTER).status(TenantStatus.ACTIVE)
                .build());
    }

    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    private static Invoice openInvoice() {
        return Invoice.builder("INV-000001", "acme").amountDue(new BigDecimal("60.00")).currency("USD")
                .status(InvoiceStatus.OPEN).issuedAt(PAID_AT.minusSeconds(3600)).build();
    }

    @Test
    @DisplayName("settling publishes the event with the charge reference")
    void markInvoicePaid_publishesTheEvent() {
        when(invoices.findById("INV-000001")).thenReturn(Optional.of(openInvoice()));
        when(invoices.markPaid("INV-000001", PAID_AT)).thenReturn(1L);

        Invoice paid = service.markInvoicePaid("acme", "INV-000001", PAID_AT, "sbx_ch_1");

        assertThat(paid.isPaid()).isTrue();
        // The publisher's ApplicationEvent overload is the one the service calls: an
        // Object-typed captor would verify the other overload and match nothing.
        ArgumentCaptor<ApplicationEvent> event = ArgumentCaptor.forClass(ApplicationEvent.class);
        verify(publisher).publishEvent(event.capture());
        assertThat(event.getValue()).isInstanceOf(InvoicePaidEvent.class);
        InvoicePaidEvent paidEvent = (InvoicePaidEvent) event.getValue();
        assertThat(paidEvent.getTenantId()).isEqualTo("acme");
        assertThat(paidEvent.getInvoiceId()).isEqualTo("INV-000001");
        assertThat(paidEvent.getPaidAt()).isEqualTo(PAID_AT);
        assertThat(paidEvent.getProviderChargeRef()).isEqualTo("sbx_ch_1");
    }

    @Test
    @DisplayName("the three-argument form still works and announces a payment with no charge reference")
    void threeArgumentForm_publishesWithoutAChargeReference() {
        when(invoices.findById("INV-000001")).thenReturn(Optional.of(openInvoice()));
        when(invoices.markPaid(anyString(), any())).thenReturn(1L);

        service.markInvoicePaid("acme", "INV-000001", PAID_AT);

        ArgumentCaptor<ApplicationEvent> event = ArgumentCaptor.forClass(ApplicationEvent.class);
        verify(publisher).publishEvent(event.capture());
        assertThat(event.getValue()).isInstanceOf(InvoicePaidEvent.class);
        assertThat(((InvoicePaidEvent) event.getValue()).getProviderChargeRef()).isNull();
    }

    @Test
    @DisplayName("a replay of an already-settled invoice announces nothing")
    void alreadyPaid_publishesNothing() {
        when(invoices.findById("INV-000001")).thenReturn(Optional.of(openInvoice().markPaid(PAID_AT)));

        Invoice paid = service.markInvoicePaid("acme", "INV-000001", PAID_AT, "sbx_ch_1");

        assertThat(paid.paidAt()).isEqualTo(PAID_AT);
        verify(publisher, never()).publishEvent(any(ApplicationEvent.class));
    }

    @Test
    @DisplayName("an invoice another call settled concurrently is not announced twice")
    void concurrentlySettled_publishesNothing() {
        when(invoices.findById("INV-000001")).thenReturn(Optional.of(openInvoice()),
                Optional.of(openInvoice().markPaid(PAID_AT)));
        when(invoices.markPaid("INV-000001", PAID_AT)).thenReturn(0L);

        Invoice paid = service.markInvoicePaid("acme", "INV-000001", PAID_AT, "sbx_ch_1");

        assertThat(paid.isPaid()).isTrue();
        verify(publisher, never()).publishEvent(any(ApplicationEvent.class));
    }
}

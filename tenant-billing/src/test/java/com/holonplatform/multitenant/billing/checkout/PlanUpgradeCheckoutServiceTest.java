package com.holonplatform.multitenant.billing.checkout;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.billing.Invoice;
import com.holonplatform.multitenant.billing.InvoiceLineItem;
import com.holonplatform.multitenant.billing.InvoiceStatus;
import com.holonplatform.multitenant.billing.PlanUpgrade;
import com.holonplatform.multitenant.billing.PlanUpgradeStatus;
import com.holonplatform.multitenant.billing.Subscription;
import com.holonplatform.multitenant.billing.SubscriptionStatus;
import com.holonplatform.multitenant.billing.TenantBillingException;
import com.holonplatform.multitenant.billing.TenantBillingService;
import com.holonplatform.multitenant.billing.internal.InvoiceDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.InvoiceLineItemDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.PlanUpgradeDatastoreHelper;
import com.holonplatform.multitenant.billing.invoicing.InvoiceNumberGenerator;
import com.holonplatform.multitenant.billing.pricing.PlanPrice;
import com.holonplatform.multitenant.billing.pricing.PlanPriceProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The upgrade checkout: what it prices, what it raises, what it refuses, and what a payment
 * applies.
 */
class PlanUpgradeCheckoutServiceTest {

    private static final Instant PERIOD_START = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant PERIOD_END = Instant.parse("2027-01-01T00:00:00Z");

    private final TenantBillingService billing = mock(TenantBillingService.class);
    private final InvoiceNumberGenerator numbers = mock(InvoiceNumberGenerator.class);
    private final InvoiceDatastoreHelper invoices = mock(InvoiceDatastoreHelper.class);
    private final InvoiceLineItemDatastoreHelper lines = mock(InvoiceLineItemDatastoreHelper.class);
    private final PlanUpgradeDatastoreHelper upgrades = mock(PlanUpgradeDatastoreHelper.class);

    private final PlanPriceProvider prices = (tenantId, plan) -> switch (plan) {
        case FREE -> Optional.of(new PlanPrice(new BigDecimal("0.00"), "USD"));
        case STARTER -> Optional.of(new PlanPrice(new BigDecimal("29.00"), "USD"));
        case PROFESSIONAL -> Optional.of(new PlanPrice(new BigDecimal("149.00"), "USD"));
        case ENTERPRISE -> Optional.of(new PlanPrice(new BigDecimal("499.00"), "USD"));
    };

    private PlanUpgradeCheckoutService service;

    @BeforeEach
    void bindTenant() {
        TenantContext.set(TenantDetails.builder("acme").plan(TenantPlan.STARTER).status(TenantStatus.ACTIVE)
                .build());
        service = new PlanUpgradeCheckoutService(billing, prices, numbers, invoices, lines, upgrades,
                RoundingMode.HALF_UP, null);
    }

    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    private static Subscription subscription(TenantPlan plan, SubscriptionStatus status) {
        return Subscription.builder("acme").plan(plan).status(status).periodStart(PERIOD_START)
                .periodEnd(PERIOD_END).build();
    }

    private void withSubscription(Subscription subscription) {
        when(billing.findByTenant("acme")).thenReturn(Optional.of(subscription));
    }

    // ── quote ─────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("an upgrade is quoted as payable, with the platform's own proration")
    void quote_pricesAnUpgrade() {
        withSubscription(subscription(TenantPlan.STARTER, SubscriptionStatus.ACTIVE));

        UpgradeQuote quote = service.quote("acme", TenantPlan.PROFESSIONAL).orElseThrow();

        assertThat(quote.payable()).isTrue();
        assertThat(quote.refusal()).isNull();
        assertThat(quote.fromPlan()).isEqualTo(TenantPlan.STARTER);
        assertThat(quote.toPlan()).isEqualTo(TenantPlan.PROFESSIONAL);
        assertThat(quote.netDue()).isEqualByComparingTo(quote.charge().subtract(quote.credit()));
        assertThat(quote.netDue()).isPositive();
        assertThat(quote.currency()).isEqualTo("USD");
        // A quote writes nothing.
        verify(billing, never()).saveInvoice(any());
        verify(upgrades, never()).insert(any());
    }

    @Test
    @DisplayName("a downgrade is quoted but not payable: the checkout sells upgrades only")
    void quote_refusesADowngrade() {
        withSubscription(subscription(TenantPlan.PROFESSIONAL, SubscriptionStatus.ACTIVE));

        UpgradeQuote quote = service.quote("acme", TenantPlan.STARTER).orElseThrow();

        assertThat(quote.payable()).isFalse();
        assertThat(quote.netDue()).isNegative();
        assertThat(quote.refusal()).contains("immediate plan change");
    }

    @Test
    @DisplayName("nothing is quoted without a subscription, for the same plan, or without a price")
    void quote_isEmptyWhenItCannotPrice() {
        when(billing.findByTenant("acme")).thenReturn(Optional.empty());
        assertThat(service.quote("acme", TenantPlan.PROFESSIONAL)).isEmpty();

        withSubscription(subscription(TenantPlan.STARTER, SubscriptionStatus.ACTIVE));
        assertThat(service.quote("acme", TenantPlan.STARTER)).isEmpty();

        assertThat(service.quote("acme", TenantPlan.ENTERPRISE)).isPresent();

        PlanUpgradeCheckoutService withoutPrices = new PlanUpgradeCheckoutService(billing, null, numbers, invoices,
                lines, upgrades, RoundingMode.HALF_UP, null);
        assertThat(withoutPrices.quote("acme", TenantPlan.PROFESSIONAL)).isEmpty();
    }

    @Test
    @DisplayName("a subscription that can no longer change plan is not quoted")
    void quote_isEmptyForATerminalSubscription() {
        withSubscription(subscription(TenantPlan.STARTER, SubscriptionStatus.CANCELLED));

        assertThat(service.quote("acme", TenantPlan.PROFESSIONAL)).isEmpty();
    }

    // ── start ─────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("starting a checkout raises the invoice, its lines and the pending upgrade - and leaves the plan alone")
    void start_raisesInvoiceAndPendingUpgrade() {
        withSubscription(subscription(TenantPlan.STARTER, SubscriptionStatus.ACTIVE));
        when(invoices.findByExternalRef(anyString())).thenReturn(Optional.empty());
        when(numbers.nextInvoiceNumber("acme")).thenReturn("INV-000001");
        when(billing.saveInvoice(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(upgrades.insert(any())).thenAnswer(invocation -> invocation.getArgument(0));

        PlanUpgradeCheckoutService.UpgradeCheckout checkout = service.start("acme", TenantPlan.PROFESSIONAL);

        assertThat(checkout.invoice().invoiceId()).isEqualTo("INV-000001");
        assertThat(checkout.invoice().status()).isEqualTo(InvoiceStatus.OPEN);
        assertThat(checkout.invoice().amountDue()).isEqualByComparingTo(checkout.proration().netDue());
        assertThat(checkout.invoice().externalRef()).startsWith("upgrade:acme:");
        assertThat(checkout.upgrade().status()).isEqualTo(PlanUpgradeStatus.PENDING);
        assertThat(checkout.upgrade().invoiceId()).isEqualTo("INV-000001");
        assertThat(checkout.upgrade().toPlan()).isEqualTo(TenantPlan.PROFESSIONAL);
        // The plan is not switched here: that is what the payment does.
        verify(billing, never()).changePlan(anyString(), any());

        org.mockito.ArgumentCaptor<InvoiceLineItem> captor =
                org.mockito.ArgumentCaptor.forClass(InvoiceLineItem.class);
        verify(lines, org.mockito.Mockito.times(2)).insert(captor.capture());
        List<InvoiceLineItem> written = captor.getAllValues();
        assertThat(written).hasSize(2);
        assertThat(written.get(0).amount()).isEqualByComparingTo(checkout.proration().chargeAmount());
        assertThat(written.get(1).amount()).isEqualByComparingTo(checkout.proration().creditAmount().negate());
        // The lines add up to the invoice total, which is the reconciliation invariant.
        assertThat(written.stream().map(InvoiceLineItem::amount).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo(checkout.invoice().amountDue());
        // The lines read as a person would write them: the plans by name and a date, not an instant
        // with a time zone, because they are printed on the invoice and on the receipt.
        assertThat(written.get(0).description()).isEqualTo("Upgrade to PROFESSIONAL until 2027-01-01");
        assertThat(written.get(1).description()).matches("Unused STARTER plan from \\d{4}-\\d{2}-\\d{2}");
    }

    @Test
    @DisplayName("a second checkout is refused while an upgrade is still waiting to be paid")
    void start_refusesASecondPendingUpgrade() {
        withSubscription(subscription(TenantPlan.STARTER, SubscriptionStatus.ACTIVE));
        when(upgrades.findPending("acme")).thenReturn(Optional.of(PlanUpgrade.pending("INV-000001", "acme",
                TenantPlan.STARTER, TenantPlan.PROFESSIONAL, new BigDecimal("60.00"), "USD", Instant.now())));

        assertThatThrownBy(() -> service.start("acme", TenantPlan.ENTERPRISE))
                .isInstanceOf(TenantBillingException.class)
                .hasMessageContaining("pending upgrade")
                .hasMessageContaining("INV-000001");
        verify(billing, never()).saveInvoice(any());
    }

    @Test
    @DisplayName("a downgrade is refused instead of raising a negative invoice")
    void start_refusesADowngrade() {
        withSubscription(subscription(TenantPlan.PROFESSIONAL, SubscriptionStatus.ACTIVE));
        when(upgrades.findPending("acme")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.start("acme", TenantPlan.STARTER))
                .isInstanceOf(TenantBillingException.class)
                .hasMessageContaining("immediate plan change");
        verify(billing, never()).saveInvoice(any());
        verify(numbers, never()).nextInvoiceNumber(anyString());
    }

    @Test
    @DisplayName("replaying the same checkout returns the invoice that was already raised")
    void start_isIdempotentForTheSameCheckout() {
        withSubscription(subscription(TenantPlan.STARTER, SubscriptionStatus.ACTIVE));
        when(upgrades.findPending("acme")).thenReturn(Optional.empty());
        Invoice raised = Invoice.builder("INV-000001", "acme").amountDue(new BigDecimal("60.00")).currency("USD")
                .status(InvoiceStatus.OPEN).issuedAt(Instant.now()).externalRef("upgrade:acme:1:2:PROFESSIONAL")
                .build();
        when(invoices.findByExternalRef(anyString())).thenReturn(Optional.of(raised));
        PlanUpgrade stored = PlanUpgrade.pending("INV-000001", "acme", TenantPlan.STARTER, TenantPlan.PROFESSIONAL,
                new BigDecimal("60.00"), "USD", Instant.now());
        when(upgrades.findById("INV-000001")).thenReturn(Optional.of(stored));

        PlanUpgradeCheckoutService.UpgradeCheckout checkout = service.start("acme", TenantPlan.PROFESSIONAL);

        assertThat(checkout.invoice()).isSameAs(raised);
        assertThat(checkout.upgrade()).isSameAs(stored);
        // No second invoice, and no invoice number consumed: numbering stays gap-free.
        verify(billing, never()).saveInvoice(any());
        verify(numbers, never()).nextInvoiceNumber(anyString());
    }

    // ── apply ─────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("applying a pending upgrade switches the plan and marks the row applied")
    void applyPending_switchesThePlan() {
        PlanUpgrade pending = PlanUpgrade.pending("INV-000001", "acme", TenantPlan.STARTER, TenantPlan.PROFESSIONAL,
                new BigDecimal("60.00"), "USD", Instant.now());
        when(upgrades.findById("INV-000001")).thenReturn(Optional.of(pending));
        when(upgrades.markApplied(any(), any())).thenReturn(1L);

        PlanUpgrade applied = service.applyPending("acme", "INV-000001").orElseThrow();

        verify(billing).changePlan("acme", TenantPlan.PROFESSIONAL);
        assertThat(applied.status()).isEqualTo(PlanUpgradeStatus.APPLIED);
        assertThat(applied.appliedAt()).isNotNull();
    }

    @Test
    @DisplayName("an invoice that carries no pending upgrade applies nothing")
    void applyPending_isEmptyWithoutAPendingUpgrade() {
        when(upgrades.findById("INV-000002")).thenReturn(Optional.empty());
        assertThat(service.applyPending("acme", "INV-000002")).isEmpty();

        PlanUpgrade already = PlanUpgrade.pending("INV-000003", "acme", TenantPlan.STARTER, TenantPlan.PROFESSIONAL,
                new BigDecimal("60.00"), "USD", Instant.now()).applied(Instant.now());
        when(upgrades.findById("INV-000003")).thenReturn(Optional.of(already));
        assertThat(service.applyPending("acme", "INV-000003")).isEmpty();

        verify(billing, never()).changePlan(anyString(), any());
    }

    @Test
    @DisplayName("an upgrade of another tenant is never applied")
    void applyPending_refusesAnotherTenantsUpgrade() {
        PlanUpgrade foreign = PlanUpgrade.pending("INV-000009", "globex", TenantPlan.STARTER,
                TenantPlan.PROFESSIONAL, new BigDecimal("60.00"), "USD", Instant.now());
        when(upgrades.findById("INV-000009")).thenReturn(Optional.of(foreign));

        assertThatThrownBy(() -> service.applyPending("acme", "INV-000009"))
                .isInstanceOf(TenantBillingException.class)
                .hasMessageContaining("another tenant");
        verify(billing, never()).changePlan(anyString(), any());
    }
}

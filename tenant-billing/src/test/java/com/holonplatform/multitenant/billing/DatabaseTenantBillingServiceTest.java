package com.holonplatform.multitenant.billing;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.billing.internal.DatabaseTenantBillingService;
import com.holonplatform.multitenant.billing.internal.InvoiceDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.PaymentReceiptDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.PaymentRefundDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.PlanUpgradeDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.SubscriptionDatastoreHelper;
import com.holonplatform.multitenant.event.TenantPlanChangedEvent;
import com.holonplatform.multitenant.exception.TenantContextException;
import com.holonplatform.multitenant.exception.TenantMismatchException;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link DatabaseTenantBillingService}: the subscription state machine, the
 * plan-change event, and invoice idempotency/monotonicity.
 */
class DatabaseTenantBillingServiceTest {

    private final SubscriptionDatastoreHelper subscriptions = mock(SubscriptionDatastoreHelper.class);
    private final InvoiceDatastoreHelper invoices = mock(InvoiceDatastoreHelper.class);
    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    private final DatabaseTenantBillingService service =
            new DatabaseTenantBillingService(subscriptions, invoices, publisher);

    @BeforeEach
    void bindTenant() {
        // The service is tenant-scoped; every test runs with its own tenant bound, as an HTTP
        // request or a job would.
        TenantContext.set(TenantDetails.builder("acme")
                .plan(TenantPlan.FREE).status(TenantStatus.ACTIVE).build());
    }

    @AfterEach
    void cleanup() {
        TenantContext.clear();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private static Subscription subscription(String tenantId, TenantPlan plan, SubscriptionStatus status) {
        return Subscription.builder(tenantId)
                .plan(plan)
                .status(status)
                .periodStart(Instant.now().minusSeconds(3600))
                .build();
    }

    private void stubCurrent(Subscription subscription) {
        when(subscriptions.findByTenantId(subscription.tenantId())).thenReturn(Optional.of(subscription));
    }

    // ── save ──────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("save inserts a brand-new subscription")
    void save_insertsNewSubscription() {
        Subscription newOne = subscription("acme", TenantPlan.STARTER, SubscriptionStatus.ACTIVE);
        when(subscriptions.findByTenantId("acme")).thenReturn(Optional.empty());
        when(subscriptions.insert(newOne)).thenReturn(newOne);

        assertThat(service.save(newOne)).isSameAs(newOne);
        verify(subscriptions).insert(newOne);
        verify(subscriptions, never()).save(any());
    }

    @Test
    @DisplayName("save refuses to overwrite an existing, different subscription")
    void save_refusesToOverwriteExisting() {
        Subscription current = subscription("acme", TenantPlan.STARTER, SubscriptionStatus.ACTIVE);
        stubCurrent(current);
        Subscription stale = subscription("acme", TenantPlan.FREE, SubscriptionStatus.ACTIVE);

        assertThatThrownBy(() -> service.save(stale))
                .isInstanceOf(TenantBillingException.class)
                .hasMessageContaining("already exists");
        verify(subscriptions, never()).insert(any());
        verify(subscriptions, never()).save(any());
    }

    @Test
    @DisplayName("save is idempotent for an identical subscription")
    void save_isIdempotent() {
        Subscription current = subscription("acme", TenantPlan.STARTER, SubscriptionStatus.ACTIVE);
        stubCurrent(current);

        assertThat(service.save(current)).isSameAs(current);
        verify(subscriptions, never()).insert(any());
    }

    // ── changePlan ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("changePlan preserves the current status instead of forcing ACTIVE")
    void changePlan_preservesStatus() {
        Subscription current = subscription("acme", TenantPlan.STARTER, SubscriptionStatus.PAST_DUE);
        stubCurrent(current);
        when(subscriptions.transition(any(), any())).thenReturn(1L);

        Subscription updated = service.changePlan("acme", TenantPlan.PROFESSIONAL);

        assertThat(updated.plan()).isEqualTo(TenantPlan.PROFESSIONAL);
        assertThat(updated.status()).isEqualTo(SubscriptionStatus.PAST_DUE);
        verify(subscriptions).transition(eq(current), eq(updated));
    }

    @Test
    @DisplayName("changePlan refuses a CANCELLED subscription (no resurrection)")
    void changePlan_refusesCancelled() {
        Subscription current = subscription("acme", TenantPlan.STARTER, SubscriptionStatus.CANCELLED);
        stubCurrent(current);

        assertThatThrownBy(() -> service.changePlan("acme", TenantPlan.PROFESSIONAL))
                .isInstanceOf(TenantBillingException.class)
                .hasMessageContaining("CANCELLED");
        verify(subscriptions, never()).transition(any(), any());
        verifyNoInteractions(publisher);
    }

    @Test
    @DisplayName("changePlan refuses an EXPIRED subscription (no resurrection)")
    void changePlan_refusesExpired() {
        Subscription current = subscription("acme", TenantPlan.STARTER, SubscriptionStatus.EXPIRED);
        stubCurrent(current);

        assertThatThrownBy(() -> service.changePlan("acme", TenantPlan.PROFESSIONAL))
                .isInstanceOf(TenantBillingException.class);
        verify(subscriptions, never()).transition(any(), any());
    }

    @Test
    @DisplayName("changePlan fails loudly when the row changed concurrently")
    void changePlan_detectsConcurrentModification() {
        Subscription current = subscription("acme", TenantPlan.STARTER, SubscriptionStatus.ACTIVE);
        stubCurrent(current);
        when(subscriptions.transition(any(), any())).thenReturn(0L);

        assertThatThrownBy(() -> service.changePlan("acme", TenantPlan.PROFESSIONAL))
                .isInstanceOf(TenantBillingException.class)
                .hasMessageContaining("Concurrent modification");
        verifyNoInteractions(publisher);
    }

    @Test
    @DisplayName("changePlan publishes TenantPlanChangedEvent after commit, not before")
    void changePlan_publishesEventAfterCommit() {
        Subscription current = subscription("acme", TenantPlan.STARTER, SubscriptionStatus.ACTIVE);
        stubCurrent(current);
        when(subscriptions.transition(any(), any())).thenReturn(1L);
        TransactionSynchronizationManager.initSynchronization();

        service.changePlan("acme", TenantPlan.PROFESSIONAL);

        // Not yet — the transaction has not committed.
        verifyNoInteractions(publisher);

        List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
        assertThat(syncs).isNotEmpty();
        syncs.forEach(TransactionSynchronization::afterCommit);

        verify(publisher).publishEvent(any(TenantPlanChangedEvent.class));
    }

    @Test
    @DisplayName("a rolled back plan change publishes nothing")
    void changePlan_rollbackPublishesNothing() {
        Subscription current = subscription("acme", TenantPlan.STARTER, SubscriptionStatus.ACTIVE);
        stubCurrent(current);
        when(subscriptions.transition(any(), any())).thenReturn(1L);
        TransactionSynchronizationManager.initSynchronization();

        service.changePlan("acme", TenantPlan.PROFESSIONAL);
        List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
        // Rollback path: afterCommit never runs, so nothing is published.
        syncs.forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        verifyNoInteractions(publisher);
    }

    @Test
    @DisplayName("changePlan is a no-op when the plan is unchanged")
    void changePlan_samePlanIsNoOp() {
        Subscription current = subscription("acme", TenantPlan.STARTER, SubscriptionStatus.ACTIVE);
        stubCurrent(current);

        assertThat(service.changePlan("acme", TenantPlan.STARTER)).isSameAs(current);
        verify(subscriptions, never()).transition(any(), any());
        verifyNoInteractions(publisher);
    }

    // ── cancel / expire ───────────────────────────────────────────────────────

    @Test
    @DisplayName("cancel writes cancelledAt")
    void cancel_writesCancelledAt() {
        Subscription current = subscription("acme", TenantPlan.STARTER, SubscriptionStatus.ACTIVE);
        stubCurrent(current);
        when(subscriptions.transition(any(), any())).thenReturn(1L);

        Subscription cancelled = service.cancel("acme");

        assertThat(cancelled.status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(cancelled.cancelledAt()).isNotNull();
        assertThat(cancelled.cancelledAt()).isBeforeOrEqualTo(Instant.now());
    }

    @Test
    @DisplayName("cancel is idempotent and keeps the original cancellation timestamp")
    void cancel_isIdempotent() {
        Instant when = Instant.now().minusSeconds(600);
        Subscription current = Subscription.builder("acme")
                .plan(TenantPlan.STARTER)
                .status(SubscriptionStatus.CANCELLED)
                .cancelledAt(when)
                .periodStart(Instant.now().minusSeconds(3600))
                .build();
        stubCurrent(current);

        Subscription again = service.cancel("acme");

        assertThat(again.cancelledAt()).isEqualTo(when);
        verify(subscriptions, never()).transition(any(), any());
    }

    @Test
    @DisplayName("cancel refuses an already expired subscription")
    void cancel_refusesExpired() {
        Subscription current = subscription("acme", TenantPlan.STARTER, SubscriptionStatus.EXPIRED);
        stubCurrent(current);

        assertThatThrownBy(() -> service.cancel("acme"))
                .isInstanceOf(TenantBillingException.class);
        verify(subscriptions, never()).transition(any(), any());
    }

    @Test
    @DisplayName("expire moves a cancelled subscription to EXPIRED")
    void expire_fromCancelled() {
        Subscription current = Subscription.builder("acme")
                .plan(TenantPlan.STARTER)
                .status(SubscriptionStatus.CANCELLED)
                .cancelledAt(Instant.now().minusSeconds(60))
                .periodStart(Instant.now().minusSeconds(3600))
                .build();
        stubCurrent(current);
        when(subscriptions.transition(any(), any())).thenReturn(1L);

        Subscription expired = service.expire("acme");

        assertThat(expired.status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(expired.cancelledAt()).isNotNull(); // preserved
    }

    @Test
    @DisplayName("expire is idempotent")
    void expire_isIdempotent() {
        Subscription current = subscription("acme", TenantPlan.STARTER, SubscriptionStatus.EXPIRED);
        stubCurrent(current);

        assertThat(service.expire("acme")).isSameAs(current);
        verify(subscriptions, never()).transition(any(), any());
    }

    @Test
    @DisplayName("all lifecycle methods require an existing subscription")
    void lifecycleMethods_requireExistingSubscription() {
        TenantContext.set(TenantDetails.builder("ghost")
                .plan(TenantPlan.FREE).status(TenantStatus.ACTIVE).build());
        when(subscriptions.findByTenantId("ghost")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.changePlan("ghost", TenantPlan.STARTER))
                .isInstanceOf(TenantBillingException.class).hasMessageContaining("No subscription");
        assertThatThrownBy(() -> service.cancel("ghost"))
                .isInstanceOf(TenantBillingException.class).hasMessageContaining("No subscription");
        assertThatThrownBy(() -> service.expire("ghost"))
                .isInstanceOf(TenantBillingException.class).hasMessageContaining("No subscription");
    }

    // ── Invoices ──────────────────────────────────────────────────────────────

    private static Invoice invoice(String invoiceId, String tenantId, InvoiceStatus status, String externalRef) {
        return Invoice.builder(invoiceId, tenantId)
                .amountDue(new BigDecimal("29.00"))
                .currency("USD")
                .status(status)
                .issuedAt(Instant.now().minusSeconds(3600))
                .externalRef(externalRef)
                .build();
    }

    @Test
    @DisplayName("saveInvoice inserts a new invoice")
    void saveInvoice_inserts() {
        Invoice invoice = invoice("inv-1", "acme", InvoiceStatus.OPEN, "stripe-1");
        when(invoices.findByExternalRef("stripe-1")).thenReturn(Optional.empty());
        when(invoices.findById("inv-1")).thenReturn(Optional.empty());
        when(invoices.insert(invoice)).thenReturn(invoice);

        assertThat(service.saveInvoice(invoice)).isSameAs(invoice);
        verify(invoices).insert(invoice);
    }

    @Test
    @DisplayName("saveInvoice is idempotent by external reference (webhook replay)")
    void saveInvoice_idempotentByExternalRef() {
        Invoice stored = invoice("inv-1", "acme", InvoiceStatus.OPEN, "stripe-1");
        when(invoices.findByExternalRef("stripe-1")).thenReturn(Optional.of(stored));

        // Same invoice replayed, different local id (as a provider retry might produce)
        Invoice replay = invoice("inv-2", "acme", InvoiceStatus.OPEN, "stripe-1");

        assertThat(service.saveInvoice(replay)).isSameAs(stored);
        verify(invoices, never()).insert(any());
    }

    @Test
    @DisplayName("saveInvoice is idempotent for an identical invoice id")
    void saveInvoice_idempotentById() {
        Invoice stored = invoice("inv-1", "acme", InvoiceStatus.OPEN, null);
        when(invoices.findById("inv-1")).thenReturn(Optional.of(stored));

        // A genuine replay of the same invoice: identical in every field, including issuedAt.
        Invoice replay = Invoice.builder("inv-1", "acme")
                .amountDue(stored.amountDue())
                .currency(stored.currency())
                .status(InvoiceStatus.OPEN)
                .issuedAt(stored.issuedAt())
                .build();

        assertThat(service.saveInvoice(replay)).isSameAs(stored);
        verify(invoices, never()).insert(any());
    }

    @Test
    @DisplayName("PAID cannot revert to OPEN through saveInvoice")
    void saveInvoice_paidCannotRevert() {
        Invoice paid = invoice("inv-1", "acme", InvoiceStatus.PAID, null);
        when(invoices.findById("inv-1")).thenReturn(Optional.of(paid));

        Invoice stale = invoice("inv-1", "acme", InvoiceStatus.OPEN, null);

        assertThatThrownBy(() -> service.saveInvoice(stale))
                .isInstanceOf(TenantBillingException.class)
                .hasMessageContaining("PAID");
        verify(invoices, never()).insert(any());
        verify(invoices, never()).markPaid(anyString(), any());
    }

    @Test
    @DisplayName("saveInvoice promoting OPEN to PAID uses the guarded update")
    void saveInvoice_promotesToPaid() {
        Invoice open = invoice("inv-1", "acme", InvoiceStatus.OPEN, null);
        when(invoices.findById("inv-1")).thenReturn(Optional.of(open));
        when(invoices.markPaid(eq("inv-1"), any(Instant.class))).thenReturn(1L);

        Instant paidAt = Instant.now();
        Invoice submitted = open.markPaid(paidAt);

        Invoice result = service.saveInvoice(submitted);

        assertThat(result.status()).isEqualTo(InvoiceStatus.PAID);
        assertThat(result.paidAt()).isEqualTo(paidAt);
        verify(invoices).markPaid("inv-1", paidAt);
        verify(invoices, never()).insert(any());
    }

    @Test
    @DisplayName("saveInvoice refuses to rewrite an issued invoice with different content")
    void saveInvoice_refusesRewrite() {
        Invoice stored = invoice("inv-1", "acme", InvoiceStatus.OPEN, null);
        when(invoices.findById("inv-1")).thenReturn(Optional.of(stored));

        Invoice changed = Invoice.builder("inv-1", "acme")
                .amountDue(new BigDecimal("999.00"))
                .currency("USD")
                .status(InvoiceStatus.OPEN)
                .issuedAt(stored.issuedAt())
                .build();

        assertThatThrownBy(() -> service.saveInvoice(changed))
                .isInstanceOf(TenantBillingException.class)
                .hasMessageContaining("already exists");
        verify(invoices, never()).insert(any());
    }

    @Test
    @DisplayName("saveInvoice refuses an invoice id or external reference owned by another tenant")
    void saveInvoice_refusesCrossTenantKeyReuse() {
        Invoice stored = invoice("inv-1", "globex", InvoiceStatus.OPEN, "stripe-1");
        when(invoices.findByExternalRef("stripe-1")).thenReturn(Optional.of(stored));

        Invoice foreign = invoice("inv-1", "acme", InvoiceStatus.OPEN, "stripe-1");

        assertThatThrownBy(() -> service.saveInvoice(foreign))
                .isInstanceOf(TenantBillingException.class)
                .hasMessageContaining("another tenant");
        verify(invoices, never()).insert(any());
    }

    @Test
    @DisplayName("markInvoicePaid settles an open invoice and is monotonic")
    void markInvoicePaid_monotonic() {
        Invoice open = invoice("inv-1", "acme", InvoiceStatus.OPEN, null);
        when(invoices.findById("inv-1")).thenReturn(Optional.of(open));
        when(invoices.markPaid(eq("inv-1"), any(Instant.class))).thenReturn(1L);

        Instant paidAt = Instant.now();
        Invoice settled = service.markInvoicePaid("acme", "inv-1", paidAt);

        assertThat(settled.status()).isEqualTo(InvoiceStatus.PAID);
        assertThat(settled.paidAt()).isEqualTo(paidAt);
    }

    @Test
    @DisplayName("markInvoicePaid on an already paid invoice keeps the original paidAt")
    void markInvoicePaid_isIdempotent() {
        Instant firstPaid = Instant.now().minusSeconds(86400);
        Invoice paid = invoice("inv-1", "acme", InvoiceStatus.PAID, null);
        Invoice settled = Invoice.builder("inv-1", "acme")
                .amountDue(new BigDecimal("29.00")).currency("USD")
                .status(InvoiceStatus.PAID).issuedAt(paid.issuedAt()).paidAt(firstPaid).build();
        when(invoices.findById("inv-1")).thenReturn(Optional.of(settled));

        assertThat(service.markInvoicePaid("acme", "inv-1", Instant.now())).isSameAs(settled);
        verify(invoices, never()).markPaid(anyString(), any());
    }

    @Test
    @DisplayName("markInvoicePaid fails when the invoice belongs to another tenant")
    void markInvoicePaid_refusesCrossTenant() {
        Invoice foreign = invoice("inv-1", "globex", InvoiceStatus.OPEN, null);
        when(invoices.findById("inv-1")).thenReturn(Optional.of(foreign));

        assertThatThrownBy(() -> service.markInvoicePaid("acme", "inv-1", Instant.now()))
                .isInstanceOf(TenantBillingException.class);
        verify(invoices, never()).markPaid(anyString(), any());
    }

    @Test
    @DisplayName("markInvoicePaid reports a missing invoice")
    void markInvoicePaid_missingInvoice() {
        when(invoices.findById("nope")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.markInvoicePaid("acme", "nope", Instant.now()))
                .isInstanceOf(TenantBillingException.class)
                .hasMessageContaining("No invoice");
    }

    // ── Pagination / cleanup ──────────────────────────────────────────────────

    @Test
    @DisplayName("findInvoices pushes offset/limit into the query")
    void findInvoices_paginatesInQuery() {
        when(invoices.findByTenant("acme", 40, 20)).thenReturn(List.of());

        assertThat(service.findInvoices("acme", 40, 20)).isEmpty();

        verify(invoices).findByTenant("acme", 40, 20);
        verify(invoices, never()).findByTenant(anyString());
    }

    @Test
    @DisplayName("findInvoices validates pagination")
    void findInvoices_validatesPagination() {
        assertThatIllegalArgumentException().isThrownBy(() -> service.findInvoices("acme", -1, 10));
        assertThatIllegalArgumentException().isThrownBy(() -> service.findInvoices("acme", 0, 0));
        verifyNoInteractions(invoices);
    }

    @Test
    @DisplayName("deleteAll uses bulk deletes for both tables")
    void deleteAll_bulkDeletes() {
        when(subscriptions.deleteByTenantId("acme")).thenReturn(1L);
        when(invoices.deleteByTenantId("acme")).thenReturn(3L);

        service.deleteAll("acme");

        verify(subscriptions).deleteByTenantId("acme");
        verify(invoices).deleteByTenantId("acme");
    }

    @Test
    @DisplayName("deleteAll also removes the receipts, upgrades and refunds when built with their helpers")
    void deleteAll_removesTheCheckoutTables() {
        PaymentReceiptDatastoreHelper receipts = mock(PaymentReceiptDatastoreHelper.class);
        PlanUpgradeDatastoreHelper upgrades = mock(PlanUpgradeDatastoreHelper.class);
        PaymentRefundDatastoreHelper refunds = mock(PaymentRefundDatastoreHelper.class);
        DatabaseTenantBillingService withCheckout = new DatabaseTenantBillingService(subscriptions, invoices,
                publisher, receipts, upgrades, refunds);

        withCheckout.deleteAll("acme");

        // A receipt whose invoice is gone would be a record of a payment nobody can reconcile.
        verify(receipts).deleteByTenantId("acme");
        verify(upgrades).deleteByTenantId("acme");
        verify(refunds).deleteByTenantId("acme");
    }

    @Test
    @DisplayName("findInvoice answers the tenant's own invoice and treats another tenant's as absent")
    void findInvoice_isTenantScoped() {
        Invoice own = invoice("inv-1", "acme", InvoiceStatus.OPEN, null);
        Invoice foreign = invoice("inv-2", "globex", InvoiceStatus.OPEN, null);
        when(invoices.findById("inv-1")).thenReturn(Optional.of(own));
        when(invoices.findById("inv-2")).thenReturn(Optional.of(foreign));
        when(invoices.findById("inv-3")).thenReturn(Optional.empty());

        assertThat(service.findInvoice("acme", "inv-1")).contains(own);
        assertThat(service.findInvoice("acme", "inv-2")).isEmpty();
        assertThat(service.findInvoice("acme", "inv-3")).isEmpty();
    }

    // ── Tenant identity ───────────────────────────────────────────────────────

    @Test
    @DisplayName("tenant-scoped methods reject a tenant id that does not match the bound tenant")
    void tenantScopedMethods_rejectMismatch() {
        TenantContext.set(TenantDetails.builder("acme")
                .plan(TenantPlan.FREE).status(TenantStatus.ACTIVE).build());

        assertThatThrownBy(() -> service.save(subscription("globex", TenantPlan.FREE, SubscriptionStatus.ACTIVE)))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.findByTenant("globex"))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.changePlan("globex", TenantPlan.STARTER))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.cancel("globex"))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.expire("globex"))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.saveInvoice(invoice("inv-1", "globex", InvoiceStatus.OPEN, null)))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.findInvoices("globex", 0, 10))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.countInvoices("globex"))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.findInvoice("globex", "inv-1"))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.deleteAll("globex"))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.markInvoicePaid("globex", "inv-1", Instant.now()))
                .isInstanceOf(TenantMismatchException.class);

        verifyNoInteractions(subscriptions, invoices);
    }

    @Test
    @DisplayName("with no tenant bound and no platform scope the service fails closed")
    void tenantScopedMethods_failClosedWithoutTenantContext() {
        TenantContext.clear();

        assertThatThrownBy(() -> service.findByTenant("acme"))
                .isInstanceOf(TenantContextException.class);
        assertThatThrownBy(() -> service.changePlan("acme", TenantPlan.STARTER))
                .isInstanceOf(TenantContextException.class);
        assertThatThrownBy(() -> service.markInvoicePaid("acme", "inv-1", Instant.now()))
                .isInstanceOf(TenantContextException.class);
        assertThatThrownBy(() -> service.deleteAll("acme"))
                .isInstanceOf(TenantContextException.class);
        verifyNoInteractions(subscriptions, invoices);
    }

    @Test
    @DisplayName("platform-scope callers keep working with no tenant bound")
    void tenantScopedMethods_workInsidePlatformScope() {
        TenantContext.clear();
        when(subscriptions.findByTenantId("acme")).thenReturn(Optional.empty());

        assertThat(TenantContext.callInPlatformScope(() -> service.findByTenant("acme"))).isEmpty();
    }

    @Test
    @DisplayName("every write method carries @RequiresPermission({BILLING_MANAGE, ADMIN})")
    void writeMethods_arePermissionGated() throws NoSuchMethodException {
        assertWriteGated("save", Subscription.class);
        assertWriteGated("changePlan", String.class, TenantPlan.class);
        assertWriteGated("cancel", String.class);
        assertWriteGated("expire", String.class);
        assertWriteGated("markPastDue", String.class);
        assertWriteGated("reactivate", String.class);
        assertWriteGated("renewPeriod", String.class, Instant.class, Instant.class);
        assertWriteGated("saveInvoice", Invoice.class);
        assertWriteGated("markInvoicePaid", String.class, String.class, Instant.class);
        assertWriteGated("deleteAll", String.class);
    }

    private static void assertWriteGated(String name, Class<?>... parameters) throws NoSuchMethodException {
        RequiresPermission annotation = DatabaseTenantBillingService.class
                .getMethod(name, parameters).getAnnotation(RequiresPermission.class);
        assertThat(annotation)
                .as("write method '%s' must be @RequiresPermission-gated", name)
                .isNotNull();
        assertThat(annotation.value()).containsExactlyInAnyOrder("BILLING_MANAGE", "ADMIN");
    }
}

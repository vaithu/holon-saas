package com.holonplatform.multitenant.billing;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.billing.dunning.DunningPolicy;
import com.holonplatform.multitenant.billing.dunning.DunningService;
import com.holonplatform.multitenant.billing.internal.DatabaseInvoiceNumberGenerator;
import com.holonplatform.multitenant.billing.internal.DatabaseTenantBillingService;
import com.holonplatform.multitenant.billing.internal.DunningRecordDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.InvoiceDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.InvoiceLineItemDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.InvoiceNumberSequenceDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.PaymentProfileDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.SubscriptionDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.UsageRecordDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.WebhookEventLogDatastoreHelper;
import com.holonplatform.multitenant.billing.invoicing.InvoiceNumberGenerator;
import com.holonplatform.multitenant.billing.metering.UsageInvoiceService;
import com.holonplatform.multitenant.billing.metering.UsageMeteringService;
import com.holonplatform.multitenant.billing.invoicing.InvoiceNumberFormatter;
import com.holonplatform.multitenant.billing.payment.PaymentCollectionService;
import com.holonplatform.multitenant.billing.payment.PaymentMethodType;
import com.holonplatform.multitenant.billing.schedule.BillingTenantDirectory;
import com.holonplatform.multitenant.billing.schedule.DunningJob;
import com.holonplatform.multitenant.billing.schedule.SubscriptionRenewalJob;
import com.holonplatform.multitenant.billing.tax.TaxCalculator;
import com.holonplatform.multitenant.billing.webhook.PaymentWebhookEvent;
import com.holonplatform.multitenant.billing.webhook.PaymentWebhookEventParser;
import com.holonplatform.multitenant.billing.webhook.PaymentWebhookEventType;
import com.holonplatform.multitenant.billing.webhook.PaymentWebhookRequest;
import com.holonplatform.multitenant.billing.webhook.PaymentWebhookService;
import com.holonplatform.multitenant.billing.webhook.WebhookHandleResult;
import com.holonplatform.multitenant.billing.webhook.WebhookOutcome;
import com.holonplatform.multitenant.billing.webhook.WebhookSignatureVerifier;
import com.holonplatform.multitenant.job.NoOpJobLock;
import com.holonplatform.multitenant.permissions.SystemPermissionContext;
import com.holonplatform.multitenant.permissions.TenantPermissionService;
import com.holonplatform.multitenant.permissions.exception.PermissionDeniedException;
import com.holonplatform.multitenant.permissions.internal.PermissionAspect;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Authorization tests for the billing write paths.
 *
 * <p>Wraps the real services in a Spring AOP proxy carrying the real {@code PermissionAspect} and a
 * mocked {@link TenantPermissionService}, which is exactly how the framework enforces
 * {@code @RequiresPermission}: a MEMBER without {@code BILLING_MANAGE} is denied, a holder of
 * {@code BILLING_MANAGE} or a wildcard {@code ADMIN} passes, and the machine paths (webhooks and
 * scheduled jobs) succeed without any human principal because they enter
 * {@link SystemPermissionContext}.
 */
class BillingAuthorizationTest {

    private final SubscriptionDatastoreHelper subscriptions = mock(SubscriptionDatastoreHelper.class);
    private final InvoiceDatastoreHelper invoices = mock(InvoiceDatastoreHelper.class);
    private final DunningRecordDatastoreHelper dunningRecords = mock(DunningRecordDatastoreHelper.class);
    private final PaymentProfileDatastoreHelper paymentProfiles = mock(PaymentProfileDatastoreHelper.class);
    private final UsageRecordDatastoreHelper usageRecords = mock(UsageRecordDatastoreHelper.class);
    private final InvoiceLineItemDatastoreHelper lineItems = mock(InvoiceLineItemDatastoreHelper.class);
    private final InvoiceNumberSequenceDatastoreHelper sequences = mock(InvoiceNumberSequenceDatastoreHelper.class);
    private final WebhookEventLogDatastoreHelper eventLog = mock(WebhookEventLogDatastoreHelper.class);
    private final TenantBillingService billing = mock(TenantBillingService.class);

    @BeforeEach
    void bindTenant() {
        TenantContext.set(TenantDetails.builder("acme")
                .plan(TenantPlan.STARTER).status(TenantStatus.ACTIVE).build());
    }

    @AfterEach
    void cleanup() {
        TenantContext.clear();
    }

    /** Builds the same AOP proxy Spring would build around a bean carrying the permission aspect. */
    private static <T> T guarded(T target, TenantPermissionService permissionService) {
        AspectJProxyFactory factory = new AspectJProxyFactory(target);
        factory.setProxyTargetClass(true);
        factory.addAspect(new PermissionAspect(permissionService));
        return factory.getProxy();
    }

    private DatabaseTenantBillingService billingService(TenantPermissionService permissionService) {
        return guarded(new DatabaseTenantBillingService(subscriptions, invoices, event -> { }),
                permissionService);
    }

    private SubscriptionLifecycleService lifecycleService(TenantPermissionService permissionService) {
        return guarded(new SubscriptionLifecycleService(billing, null, mock(InvoiceNumberGenerator.class),
                invoices, RoundingMode.HALF_UP, null), permissionService);
    }

    private DunningService dunningService(TenantPermissionService permissionService) {
        return guarded(new DunningService(dunningRecords, billing, DunningPolicy.defaults(), null, null, null),
                permissionService);
    }

    private UsageMeteringService meteringService(TenantPermissionService permissionService) {
        return guarded(new UsageMeteringService(usageRecords, null), permissionService);
    }

    private UsageInvoiceService usageInvoiceService(TenantPermissionService permissionService) {
        return guarded(new UsageInvoiceService(usageRecords, lineItems, invoices, billing,
                mock(InvoiceNumberGenerator.class), null, new TaxCalculator(), null, RoundingMode.HALF_UP, null),
                permissionService);
    }

    private PaymentCollectionService paymentCollectionService(TenantPermissionService permissionService) {
        return guarded(new PaymentCollectionService(paymentProfiles, invoices, billing, null, null),
                permissionService);
    }

    private DatabaseInvoiceNumberGenerator invoiceNumberGenerator(TenantPermissionService permissionService) {
        return guarded(new DatabaseInvoiceNumberGenerator(sequences,
                new InvoiceNumberFormatter("INV-", 6)), permissionService);
    }

    private static Subscription activeSubscription() {
        return Subscription.builder("acme")
                .plan(TenantPlan.STARTER)
                .status(SubscriptionStatus.ACTIVE)
                .periodStart(Instant.now().minusSeconds(3600))
                .periodEnd(Instant.now().plusSeconds(3600))
                .build();
    }

    private static Invoice openInvoice() {
        return Invoice.builder("inv-1", "acme")
                .amountDue(new BigDecimal("29.00"))
                .currency("USD")
                .status(InvoiceStatus.OPEN)
                .issuedAt(Instant.now().minusSeconds(3600))
                .build();
    }

    private static UsageRecord usageRecord() {
        Instant now = Instant.now();
        return new UsageRecord("u-1", "acme", "api_calls", BigDecimal.ONE, now, now, "key-1",
                UsageRecordStatus.RECORDED, null);
    }

    // ── Denied: a MEMBER without BILLING_MANAGE ───────────────────────────────────────────────

    @Test
    @DisplayName("a member without BILLING_MANAGE cannot change the plan or settle an invoice")
    void memberWithoutBillingManage_isDeniedEverywhere() {
        TenantPermissionService member = mock(TenantPermissionService.class); // has no permission

        DatabaseTenantBillingService service = billingService(member);

        assertThatThrownBy(() -> service.save(activeSubscription())).isInstanceOf(PermissionDeniedException.class);
        assertThatThrownBy(() -> service.changePlan("acme", TenantPlan.PROFESSIONAL))
                .isInstanceOf(PermissionDeniedException.class);
        assertThatThrownBy(() -> service.cancel("acme")).isInstanceOf(PermissionDeniedException.class);
        assertThatThrownBy(() -> service.expire("acme")).isInstanceOf(PermissionDeniedException.class);
        assertThatThrownBy(() -> service.markPastDue("acme")).isInstanceOf(PermissionDeniedException.class);
        assertThatThrownBy(() -> service.reactivate("acme")).isInstanceOf(PermissionDeniedException.class);
        assertThatThrownBy(() -> service.renewPeriod("acme", Instant.now(), Instant.now().plusSeconds(60)))
                .isInstanceOf(PermissionDeniedException.class);
        assertThatThrownBy(() -> service.saveInvoice(openInvoice())).isInstanceOf(PermissionDeniedException.class);
        assertThatThrownBy(() -> service.markInvoicePaid("acme", "inv-1", Instant.now()))
                .isInstanceOf(PermissionDeniedException.class);
        assertThatThrownBy(() -> service.deleteAll("acme")).isInstanceOf(PermissionDeniedException.class);

        verifyNoInteractions(subscriptions, invoices);
    }

    @Test
    @DisplayName("a member without BILLING_MANAGE is denied on every other billing mutator")
    void memberWithoutBillingManage_isDeniedOnOtherMutators() {
        TenantPermissionService member = mock(TenantPermissionService.class);

        SubscriptionLifecycleService lifecycle = lifecycleService(member);
        assertThatThrownBy(() -> lifecycle.startTrial("acme", TenantPlan.STARTER, Instant.now(),
                Duration.ofDays(14))).isInstanceOf(PermissionDeniedException.class);
        assertThatThrownBy(() -> lifecycle.changePlanWithProration("acme", TenantPlan.PROFESSIONAL, Instant.now()))
                .isInstanceOf(PermissionDeniedException.class);

        DunningService dunning = dunningService(member);
        assertThatThrownBy(() -> dunning.onPaymentFailed("acme", "inv-1", Instant.now()))
                .isInstanceOf(PermissionDeniedException.class);
        assertThatThrownBy(() -> dunning.onPaymentSucceeded("acme", "inv-1", Instant.now()))
                .isInstanceOf(PermissionDeniedException.class);
        assertThatThrownBy(() -> dunning.processDueForTenant("acme", Instant.now()))
                .isInstanceOf(PermissionDeniedException.class);

        assertThatThrownBy(() -> meteringService(member).record(usageRecord()))
                .isInstanceOf(PermissionDeniedException.class);

        assertThatThrownBy(() -> usageInvoiceService(member).issueInvoice("acme",
                Instant.now().minusSeconds(3600), Instant.now())).isInstanceOf(PermissionDeniedException.class);

        PaymentCollectionService payments = paymentCollectionService(member);
        assertThatThrownBy(() -> payments.registerCustomer("acme", "a@b.c", "Acme"))
                .isInstanceOf(PermissionDeniedException.class);
        assertThatThrownBy(() -> payments.attachPaymentMethod("acme", "tok", PaymentMethodType.CARD, "4242", 1, 2030))
                .isInstanceOf(PermissionDeniedException.class);
        assertThatThrownBy(() -> payments.payInvoice("acme", "inv-1", "key"))
                .isInstanceOf(PermissionDeniedException.class);
        assertThatThrownBy(() -> payments.refund("acme", "ch_1", new BigDecimal("10.00"), "USD", "key", "test"))
                .isInstanceOf(PermissionDeniedException.class);

        assertThatThrownBy(() -> invoiceNumberGenerator(member).nextInvoiceNumber("acme"))
                .isInstanceOf(PermissionDeniedException.class);

        verifyNoInteractions(subscriptions, invoices, dunningRecords, paymentProfiles, usageRecords, sequences);
    }

    // ── Allowed: ADMIN and holders of BILLING_MANAGE ─────────────────────────────────────────

    @Test
    @DisplayName("ADMIN (wildcard permission) can change the plan")
    void admin_canChangePlan() {
        TenantPermissionService admin = mock(TenantPermissionService.class);
        when(admin.currentUserHasPermission("ADMIN")).thenReturn(true);
        when(subscriptions.findByTenantId("acme")).thenReturn(Optional.of(activeSubscription()));
        when(subscriptions.transition(any(), any())).thenReturn(1L);

        Subscription updated = billingService(admin).changePlan("acme", TenantPlan.PROFESSIONAL);

        assertThat(updated.plan()).isEqualTo(TenantPlan.PROFESSIONAL);
    }

    @Test
    @DisplayName("a holder of BILLING_MANAGE can change the plan and start a trial")
    void billingManageHolder_canWrite() {
        TenantPermissionService holder = mock(TenantPermissionService.class);
        when(holder.currentUserHasPermission("BILLING_MANAGE")).thenReturn(true);
        when(subscriptions.findByTenantId("acme")).thenReturn(Optional.of(activeSubscription()));
        when(subscriptions.transition(any(), any())).thenReturn(1L);
        when(billing.save(any())).thenAnswer(inv -> inv.getArgument(0));

        Subscription updated = billingService(holder).changePlan("acme", TenantPlan.PROFESSIONAL);
        assertThat(updated.plan()).isEqualTo(TenantPlan.PROFESSIONAL);

        Subscription trial = lifecycleService(holder).startTrial("acme", TenantPlan.STARTER, Instant.now(),
                Duration.ofDays(14));
        assertThat(trial.status()).isEqualTo(SubscriptionStatus.TRIALING);
    }

    // ── Machine paths: explicit system scope ─────────────────────────────────────────────────

    @Test
    @DisplayName("a write inside SystemPermissionContext succeeds with no human permission")
    void systemScope_allowsBillingWrite() {
        TenantPermissionService nobody = mock(TenantPermissionService.class);
        when(subscriptions.findByTenantId("acme")).thenReturn(Optional.of(activeSubscription()));
        when(subscriptions.transition(any(), any())).thenReturn(1L);

        DatabaseTenantBillingService service = billingService(nobody);

        Subscription updated = SystemPermissionContext.callAsSystem(
                () -> service.changePlan("acme", TenantPlan.PROFESSIONAL));

        assertThat(updated.plan()).isEqualTo(TenantPlan.PROFESSIONAL);
        assertThat(SystemPermissionContext.isSystemCall()).isFalse();
    }

    @Test
    @DisplayName("the payment webhook path applies billing writes inside a system permission scope")
    void webhookPath_runsInsideSystemScope() {
        WebhookSignatureVerifier verifier = mock(WebhookSignatureVerifier.class);
        when(verifier.verify(any())).thenReturn(true);
        PaymentWebhookEventParser parser = r -> new PaymentWebhookEvent("stripe", "evt_1",
                PaymentWebhookEventType.INVOICE_PAID, "acme", "inv-1", Instant.parse("2025-01-01T12:00:00Z"));
        TenantDetailsLoader loader = id -> TenantDetails.builder("acme").plan(TenantPlan.STARTER).build();

        when(eventLog.insertIfAbsent(any())).thenReturn(true);
        when(eventLog.findLatestProcessedOccurredAt(anyString(), anyString(), anyString())).thenReturn(null);
        Invoice invoice = openInvoice();
        when(invoices.findById("inv-1")).thenReturn(Optional.of(invoice));

        AtomicBoolean billingSawSystemScope = new AtomicBoolean(false);
        doAnswer(inv -> {
            billingSawSystemScope.set(SystemPermissionContext.isSystemCall());
            return invoice.markPaid(Instant.now());
        }).when(billing).markInvoicePaid(eq("acme"), eq("inv-1"), any(Instant.class));

        DunningService dunning = mock(DunningService.class);
        AtomicBoolean dunningSawSystemScope = new AtomicBoolean(false);
        when(dunning.onPaymentSucceeded(eq("acme"), eq("inv-1"), any(Instant.class))).thenAnswer(inv -> {
            dunningSawSystemScope.set(SystemPermissionContext.isSystemCall());
            return Optional.empty();
        });

        PaymentWebhookService webhook = new PaymentWebhookService(verifier, parser, loader, eventLog,
                invoices, billing, dunning, null);

        WebhookHandleResult result = webhook.handle(new PaymentWebhookRequest("stripe", "{\"id\":\"evt_1\"}",
                Map.of()));

        assertThat(result.outcome()).isEqualTo(WebhookOutcome.PROCESSED);
        assertThat(billingSawSystemScope).isTrue();
        assertThat(dunningSawSystemScope).isTrue();
        assertThat(SystemPermissionContext.isSystemCall()).isFalse();
    }

    @Test
    @DisplayName("the scheduled dunning job runs each tenant inside a system permission scope")
    void dunningJob_runsInsideSystemScope() {
        BillingTenantDirectory directory = () -> List.of(
                TenantDetails.builder("acme").plan(TenantPlan.STARTER).build());
        DunningService dunning = mock(DunningService.class);
        AtomicBoolean sawSystemScope = new AtomicBoolean(false);
        when(dunning.processDueForTenant(eq("acme"), any(Instant.class))).thenAnswer(inv -> {
            sawSystemScope.set(SystemPermissionContext.isSystemCall());
            return List.of();
        });

        DunningJob job = new DunningJob(directory, new NoOpJobLock(), dunning, Duration.ofMinutes(5), null);
        DunningJob.DunningRunReport report = job.run(Instant.now());

        assertThat(report.scannedTenants()).isEqualTo(1);
        assertThat(sawSystemScope).isTrue();
        assertThat(SystemPermissionContext.isSystemCall()).isFalse();
    }

    @Test
    @DisplayName("the scheduled renewal job runs each tenant inside a system permission scope")
    void renewalJob_runsInsideSystemScope() {
        BillingTenantDirectory directory = () -> List.of(
                TenantDetails.builder("acme").plan(TenantPlan.STARTER).build());
        AtomicBoolean sawSystemScope = new AtomicBoolean(false);
        when(billing.findByTenant("acme")).thenAnswer(inv -> {
            sawSystemScope.set(SystemPermissionContext.isSystemCall());
            return Optional.of(activeSubscription());
        });

        SubscriptionRenewalJob job = new SubscriptionRenewalJob(directory, new NoOpJobLock(), billing,
                mock(DunningService.class), null, null, mock(InvoiceNumberGenerator.class), invoices,
                new TaxCalculator(), null, RoundingMode.HALF_UP, Duration.ofDays(30), Duration.ofMinutes(5), null);
        SubscriptionRenewalJob.RenewalRunReport report = job.run(Instant.now());

        assertThat(report.scannedTenants()).isEqualTo(1);
        assertThat(sawSystemScope).isTrue();
        assertThat(SystemPermissionContext.isSystemCall()).isFalse();
    }

    @Test
    @DisplayName("the system scope does not leak: a later unprivileged call is still denied")
    void systemScope_doesNotLeakToLaterCalls() {
        TenantPermissionService nobody = mock(TenantPermissionService.class);
        DatabaseTenantBillingService service = billingService(nobody);
        when(subscriptions.findByTenantId("acme")).thenReturn(Optional.of(activeSubscription()));
        when(subscriptions.transition(any(), any())).thenReturn(1L);

        assertThatCode(() -> SystemPermissionContext.runAsSystem(
                () -> service.cancel("acme"))).doesNotThrowAnyException();

        assertThatThrownBy(() -> service.expire("acme")).isInstanceOf(PermissionDeniedException.class);
    }
}

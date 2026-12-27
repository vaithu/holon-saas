package com.holonplatform.multitenant.billing.config;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.billing.SubscriptionLifecycleService;
import com.holonplatform.multitenant.billing.TenantBillingService;
import com.holonplatform.multitenant.billing.checkout.InvoicePaidListener;
import com.holonplatform.multitenant.billing.checkout.PlanUpgradeCheckoutService;
import com.holonplatform.multitenant.billing.dunning.DunningPolicy;
import com.holonplatform.multitenant.billing.dunning.DunningService;
import com.holonplatform.multitenant.billing.internal.DatabaseInvoiceNumberGenerator;
import com.holonplatform.multitenant.billing.internal.DefaultBillingTenantDirectory;
import com.holonplatform.multitenant.billing.internal.DunningRecordDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.InvoiceDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.InvoiceLineItemDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.InvoiceNumberSequenceDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.PaymentProfileDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.PaymentReceiptDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.PaymentRefundDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.PlanUpgradeDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.UsageRecordDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.WebhookEventLogDatastoreHelper;
import com.holonplatform.multitenant.billing.invoicing.InvoiceNumberFormatter;
import com.holonplatform.multitenant.billing.invoicing.InvoiceNumberGenerator;
import com.holonplatform.multitenant.billing.metering.UsageInvoiceService;
import com.holonplatform.multitenant.billing.metering.UsageMeteringService;
import com.holonplatform.multitenant.billing.payment.PaymentCollectionService;
import com.holonplatform.multitenant.billing.payment.PaymentGateway;
import com.holonplatform.multitenant.billing.payment.SandboxPaymentGateway;
import com.holonplatform.multitenant.billing.pricing.PlanPriceProvider;
import com.holonplatform.multitenant.billing.pricing.UsagePriceProvider;
import com.holonplatform.multitenant.billing.receipt.PaymentReceiptService;
import com.holonplatform.multitenant.billing.refund.PaymentRefundService;
import com.holonplatform.multitenant.billing.schedule.BillingTenantDirectory;
import com.holonplatform.multitenant.billing.schedule.DunningJob;
import com.holonplatform.multitenant.billing.schedule.SubscriptionRenewalJob;
import com.holonplatform.multitenant.billing.schedule.UsageReconciliationJob;
import com.holonplatform.multitenant.billing.tax.TaxCalculator;
import com.holonplatform.multitenant.billing.tax.TaxRule;
import com.holonplatform.multitenant.billing.webhook.HmacWebhookSignatureVerifier;
import com.holonplatform.multitenant.billing.webhook.PaymentWebhookEventParser;
import com.holonplatform.multitenant.billing.webhook.PaymentWebhookService;
import com.holonplatform.multitenant.billing.webhook.WebhookSignatureVerifier;
import com.holonplatform.multitenant.job.JobLock;
import com.holonplatform.multitenant.job.JobRunRecorder;

import jakarta.persistence.EntityManagerFactory;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.RoundingMode;
import java.time.Clock;

/**
 * Spring Boot auto-configuration for the billing &amp; monetisation slice: payment gateway SPI
 * wiring, inbound payment webhooks, dunning, proration/trials, usage metering, gap-free invoice
 * numbering, tax and the three scheduled billing jobs.
 *
 * <p>Ordered after {@link TenantBillingAutoConfiguration} (which contributes the
 * {@link TenantBillingService} and the invoice/subscription datastore helpers) and after
 * {@code JobLockAutoConfiguration} (the scheduled jobs are only registered when a
 * {@link JobLock} bean exists — a bare {@code @Scheduled} method without cluster-wide exclusion
 * would double-invoice in a multi-instance deployment).
 *
 * <h2>Registered beans (each backs off to an application-supplied bean)</h2>
 * <ul>
 *   <li>datastore helpers for usage records, invoice line items, invoice number sequence,
 *       webhook events, payment profiles and dunning records;</li>
 *   <li>{@link TaxCalculator} (stateless) and, only when {@code
 *       holon.tenant.billing.tax.rate} is configured, a {@link TaxRule}. No rate is invented:
 *       without a rule no tax is added;</li>
 *   <li>{@link InvoiceNumberGenerator} — {@link DatabaseInvoiceNumberGenerator}, gap-free per
 *       tenant inside the invoice's own transaction;</li>
 *   <li>{@link PaymentGateway} — {@link SandboxPaymentGateway} <em>only</em> when {@code
 *       holon.tenant.billing.payment.sandbox-enabled=true}. Without a gateway every charge
 *       resolves to {@code NOT_CONFIGURED} and nothing is marked paid;</li>
 *   <li>{@link PaymentCollectionService}, {@link DunningPolicy}, {@link DunningService},
 *       {@link PaymentWebhookService} + {@link WebhookSignatureVerifier} (the webhook beans
 *       only when {@code holon.tenant.billing.webhook.provider-id} is set — a blank secret
 *       makes verification fail closed), {@link SubscriptionLifecycleService},
 *       {@link UsageMeteringService}, {@link UsageInvoiceService};</li>
 *   <li>{@link BillingTenantDirectory} and the {@link SubscriptionRenewalJob},
 *       {@link DunningJob} and {@link UsageReconciliationJob} jobs. Each job is registered only
 *       when a {@code JobLock} bean exists and can be disabled with
 *       {@code holon.tenant.billing.<job>.enabled=false}.</li>
 * </ul>
 *
 * <h2>Transactions and tenant scope</h2>
 * <p>Every service receives the application's {@link TransactionTemplate} (or one built from
 * the {@link PlatformTransactionManager}) and begins its transaction <em>inside</em> the caller's
 * tenant/platform scope, as the framework requires: a JPA transaction acquires its connection when
 * it begins, so wrapping {@code @Transactional} around in-body scope switching would bind the
 * wrong schema. When neither a {@code TransactionTemplate} nor a transaction manager bean exists
 * (a unit-test context) the services fall back to the datastore's own transaction handling.
 *
 * <p>Plan and usage <em>prices</em> are deliberately not configured here: they must come from
 * {@link PlanPriceProvider} / {@link UsagePriceProvider} beans. Both are optional dependencies —
 * absent pricing makes proration, renewal and usage invoicing fail closed instead of billing zero.
 */
@AutoConfiguration(after = TenantBillingAutoConfiguration.class,
        afterName = "com.holonplatform.multitenant.job.JobLockAutoConfiguration")
@EnableConfigurationProperties(TenantBillingProperties.class)
@EnableScheduling
public class TenantBillingMeteringAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(TenantBillingMeteringAutoConfiguration.class);

    // ── Datastore helpers ────────────────────────────────────────────────────

    @Bean
    @ConditionalOnMissingBean(UsageRecordDatastoreHelper.class)
    public UsageRecordDatastoreHelper usageRecordDatastoreHelper(Datastore datastore) {
        return new UsageRecordDatastoreHelper(datastore);
    }

    @Bean
    @ConditionalOnMissingBean(InvoiceLineItemDatastoreHelper.class)
    public InvoiceLineItemDatastoreHelper invoiceLineItemDatastoreHelper(Datastore datastore) {
        return new InvoiceLineItemDatastoreHelper(datastore);
    }

    @Bean
    @ConditionalOnMissingBean(InvoiceNumberSequenceDatastoreHelper.class)
    public InvoiceNumberSequenceDatastoreHelper invoiceNumberSequenceDatastoreHelper(Datastore datastore) {
        return new InvoiceNumberSequenceDatastoreHelper(datastore);
    }

    @Bean
    @ConditionalOnMissingBean(WebhookEventLogDatastoreHelper.class)
    public WebhookEventLogDatastoreHelper webhookEventLogDatastoreHelper(Datastore datastore) {
        return new WebhookEventLogDatastoreHelper(datastore);
    }

    @Bean
    @ConditionalOnMissingBean(PaymentProfileDatastoreHelper.class)
    public PaymentProfileDatastoreHelper paymentProfileDatastoreHelper(Datastore datastore) {
        return new PaymentProfileDatastoreHelper(datastore);
    }

    @Bean
    @ConditionalOnMissingBean(DunningRecordDatastoreHelper.class)
    public DunningRecordDatastoreHelper dunningRecordDatastoreHelper(Datastore datastore) {
        return new DunningRecordDatastoreHelper(datastore);
    }

    @Bean
    @ConditionalOnMissingBean(PaymentReceiptDatastoreHelper.class)
    public PaymentReceiptDatastoreHelper paymentReceiptDatastoreHelper(Datastore datastore) {
        return new PaymentReceiptDatastoreHelper(datastore);
    }

    @Bean
    @ConditionalOnMissingBean(PlanUpgradeDatastoreHelper.class)
    public PlanUpgradeDatastoreHelper planUpgradeDatastoreHelper(Datastore datastore) {
        return new PlanUpgradeDatastoreHelper(datastore);
    }

    @Bean
    @ConditionalOnMissingBean(PaymentRefundDatastoreHelper.class)
    public PaymentRefundDatastoreHelper paymentRefundDatastoreHelper(Datastore datastore) {
        return new PaymentRefundDatastoreHelper(datastore);
    }

    // ── Tax and invoice numbering ────────────────────────────────────────────

    @Bean
    @ConditionalOnMissingBean(TaxCalculator.class)
    public TaxCalculator taxCalculator() {
        return new TaxCalculator();
    }

    /**
     * Only registered when a rate is configured: an absent rate means "no tax", never "0%".
     * The condition is on the property rather than on the bound value so a blank rate fails at
     * binding time instead of silently producing a zero-tax rule.
     */
    @Bean
    @ConditionalOnMissingBean(TaxRule.class)
    @ConditionalOnProperty(prefix = "holon.tenant.billing.tax", name = "rate")
    public TaxRule billingTaxRule(TenantBillingProperties properties) {
        TenantBillingProperties.Tax tax = properties.getTax();
        RoundingMode roundingMode = tax.getRoundingMode() != null
                ? tax.getRoundingMode()
                : properties.getRoundingMode();
        return new TaxRule(tax.getName(), tax.getRate(), tax.getScale(), roundingMode);
    }

    @Bean
    @ConditionalOnMissingBean(InvoiceNumberGenerator.class)
    public InvoiceNumberGenerator billingInvoiceNumberGenerator(
            InvoiceNumberSequenceDatastoreHelper sequenceHelper, TenantBillingProperties properties) {
        TenantBillingProperties.Invoice invoice = properties.getInvoice();
        return new DatabaseInvoiceNumberGenerator(sequenceHelper,
                new InvoiceNumberFormatter(invoice.getPrefix(), invoice.getPadding()));
    }

    // ── Payment gateway ──────────────────────────────────────────────────────

    /**
     * The sandbox gateway accepts every charge, so it is opt-in
     * ({@code holon.tenant.billing.payment.sandbox-enabled=true}) and never active by default.
     */
    @Bean
    @ConditionalOnMissingBean(PaymentGateway.class)
    @ConditionalOnProperty(prefix = "holon.tenant.billing.payment", name = "sandbox-enabled",
            havingValue = "true")
    public PaymentGateway sandboxPaymentGateway() {
        log.warn("SandboxPaymentGateway is enabled (holon.tenant.billing.payment.sandbox-enabled=true): "
                + "every charge succeeds in memory. Never enable this in production.");
        return new SandboxPaymentGateway();
    }

    // ── Payment collection, dunning, lifecycle, webhooks ─────────────────────

    @Bean
    @ConditionalOnMissingBean(PaymentCollectionService.class)
    public PaymentCollectionService paymentCollectionService(
            PaymentProfileDatastoreHelper profileHelper,
            InvoiceDatastoreHelper invoiceHelper,
            TenantBillingService billingService,
            ObjectProvider<PaymentGateway> gatewayProvider,
            ObjectProvider<TransactionTemplate> transactionTemplateProvider,
            ObjectProvider<PlatformTransactionManager> transactionManagerProvider) {
        // A null gateway is meaningful here: the service then reports NOT_CONFIGURED rather
        // than failing to start. Unknown provider responses never mark an invoice paid.
        return new PaymentCollectionService(profileHelper, invoiceHelper, billingService,
                gatewayProvider.getIfAvailable(),
                transactionTemplate(transactionTemplateProvider, transactionManagerProvider));
    }

    @Bean
    @ConditionalOnMissingBean(DunningPolicy.class)
    public DunningPolicy billingDunningPolicy(TenantBillingProperties properties) {
        TenantBillingProperties.Dunning dunning = properties.getDunning();
        return new DunningPolicy(dunning.getRetrySchedule(), dunning.getGracePeriod());
    }

    @Bean
    @ConditionalOnMissingBean(DunningService.class)
    public DunningService dunningService(
            DunningRecordDatastoreHelper dunningHelper,
            TenantBillingService billingService,
            DunningPolicy dunningPolicy,
            ObjectProvider<PaymentCollectionService> paymentCollectionServiceProvider,
            ApplicationEventPublisher eventPublisher,
            ObjectProvider<TransactionTemplate> transactionTemplateProvider,
            ObjectProvider<PlatformTransactionManager> transactionManagerProvider) {
        return new DunningService(dunningHelper, billingService, dunningPolicy,
                paymentCollectionServiceProvider.getIfAvailable(), eventPublisher,
                transactionTemplate(transactionTemplateProvider, transactionManagerProvider));
    }

    @Bean
    @ConditionalOnMissingBean(SubscriptionLifecycleService.class)
    public SubscriptionLifecycleService subscriptionLifecycleService(
            TenantBillingService billingService,
            ObjectProvider<PlanPriceProvider> priceProvider,
            InvoiceNumberGenerator invoiceNumberGenerator,
            InvoiceDatastoreHelper invoiceHelper,
            TenantBillingProperties properties,
            ObjectProvider<TransactionTemplate> transactionTemplateProvider,
            ObjectProvider<PlatformTransactionManager> transactionManagerProvider) {
        return new SubscriptionLifecycleService(billingService, priceProvider.getIfAvailable(),
                invoiceNumberGenerator, invoiceHelper, properties.getRoundingMode(),
                transactionTemplate(transactionTemplateProvider, transactionManagerProvider));
    }

    // ── Upgrade checkout, receipts and the invoice-paid listener ─────────────

    @Bean
    @ConditionalOnMissingBean(PaymentReceiptService.class)
    public PaymentReceiptService paymentReceiptService(PaymentReceiptDatastoreHelper receiptHelper) {
        return new PaymentReceiptService(receiptHelper);
    }

    /**
     * Recorded refunds. It needs the payment collection service (the gateway call itself) and the
     * receipt service's table (what was paid is what bounds a refund), so an application without
     * them gets no refund service rather than one that cannot work.
     */
    @Bean
    @ConditionalOnMissingBean(PaymentRefundService.class)
    @ConditionalOnBean({ PaymentCollectionService.class, PaymentReceiptDatastoreHelper.class,
            InvoiceDatastoreHelper.class })
    public PaymentRefundService paymentRefundService(
            PaymentRefundDatastoreHelper refundHelper,
            InvoiceDatastoreHelper invoiceHelper,
            PaymentReceiptDatastoreHelper receiptHelper,
            PaymentCollectionService paymentCollection,
            ObjectProvider<TransactionTemplate> transactionTemplateProvider,
            ObjectProvider<PlatformTransactionManager> transactionManagerProvider) {
        return new PaymentRefundService(refundHelper, invoiceHelper, receiptHelper, paymentCollection,
                transactionTemplate(transactionTemplateProvider, transactionManagerProvider));
    }

    /**
     * The upgrade checkout: it raises the invoice for a prorated upgrade and records the pending
     * upgrade the payment will apply, instead of switching the plan before anyone has paid.
     */
    @Bean
    @ConditionalOnMissingBean(PlanUpgradeCheckoutService.class)
    public PlanUpgradeCheckoutService planUpgradeCheckoutService(
            TenantBillingService billingService,
            ObjectProvider<PlanPriceProvider> priceProvider,
            InvoiceNumberGenerator invoiceNumberGenerator,
            InvoiceDatastoreHelper invoiceHelper,
            InvoiceLineItemDatastoreHelper lineItemHelper,
            PlanUpgradeDatastoreHelper upgradeHelper,
            TenantBillingProperties properties,
            ObjectProvider<TransactionTemplate> transactionTemplateProvider,
            ObjectProvider<PlatformTransactionManager> transactionManagerProvider) {
        return new PlanUpgradeCheckoutService(billingService, priceProvider.getIfAvailable(),
                invoiceNumberGenerator, invoiceHelper, lineItemHelper, upgradeHelper,
                properties.getRoundingMode(),
                transactionTemplate(transactionTemplateProvider, transactionManagerProvider));
    }

    /**
     * Applies a pending upgrade and issues the receipt when an invoice is paid.
     *
     * <p>Registered only when a {@link TenantDetailsLoader} bean exists: the listener has to bind
     * the tenant before its own transaction begins, and it reads the tenant record to do that. An
     * application with no tenant loader gets no automatic upgrade and no receipt, and the log says
     * so at startup rather than leaving it to be discovered on the first payment.
     */
    @Bean
    @ConditionalOnMissingBean(InvoicePaidListener.class)
    @ConditionalOnBean(TenantDetailsLoader.class)
    public InvoicePaidListener invoicePaidListener(
            TenantDetailsLoader tenantDetailsLoader,
            PlanUpgradeCheckoutService checkoutService,
            PaymentReceiptService receiptService,
            InvoiceDatastoreHelper invoiceHelper,
            PaymentProfileDatastoreHelper profileHelper,
            ObjectProvider<PlatformTransactionManager> transactionManagerProvider) {
        return new InvoicePaidListener(tenantDetailsLoader, checkoutService, receiptService, invoiceHelper,
                profileHelper, transactionManagerProvider.getIfAvailable());
    }

    /**
     * Registered only when {@code holon.tenant.billing.webhook.provider-id} is configured: an
     * application that does not receive webhooks gets no verifier, and one that does must state
     * which provider it accepts. A blank secret still registers — it makes every verification
     * fail closed with a warning rather than silently accepting unsigned events.
     */
    @Bean
    @ConditionalOnMissingBean(WebhookSignatureVerifier.class)
    @ConditionalOnProperty(prefix = "holon.tenant.billing.webhook", name = "provider-id")
    public WebhookSignatureVerifier billingWebhookSignatureVerifier(TenantBillingProperties properties) {
        TenantBillingProperties.Webhook webhook = properties.getWebhook();
        if (webhook.getSecret() == null || webhook.getSecret().isBlank()) {
            log.warn("holon.tenant.billing.webhook.provider-id is set but "
                    + "holon.tenant.billing.webhook.secret is blank: every inbound webhook will be "
                    + "refused until a secret is configured.");
        }
        // A blank timestamp header is the documented opt-out of timestamp replay protection.
        String timestampHeader = webhook.getTimestampHeader() != null
                && webhook.getTimestampHeader().isBlank() ? null : webhook.getTimestampHeader();
        return new HmacWebhookSignatureVerifier(webhook.getProviderId(), webhook.getSecret(),
                webhook.getSignatureHeader(), webhook.getSignaturePrefix(), timestampHeader,
                webhook.getTolerance(), Clock.systemUTC());
    }

    @Bean
    @ConditionalOnMissingBean(PaymentWebhookService.class)
    @ConditionalOnProperty(prefix = "holon.tenant.billing.webhook", name = "provider-id")
    public PaymentWebhookService paymentWebhookService(
            ObjectProvider<WebhookSignatureVerifier> signatureVerifierProvider,
            ObjectProvider<PaymentWebhookEventParser> eventParserProvider,
            ObjectProvider<TenantDetailsLoader> tenantDetailsLoaderProvider,
            WebhookEventLogDatastoreHelper eventLogHelper,
            InvoiceDatastoreHelper invoiceHelper,
            TenantBillingService billingService,
            DunningService dunningService,
            ObjectProvider<TransactionTemplate> transactionTemplateProvider,
            ObjectProvider<PlatformTransactionManager> transactionManagerProvider) {
        WebhookSignatureVerifier signatureVerifier = signatureVerifierProvider.getIfAvailable();
        if (signatureVerifier == null) {
            throw new IllegalStateException("A PaymentWebhookService was requested but no "
                    + "WebhookSignatureVerifier bean is available; webhooks cannot be verified.");
        }
        // Both the parser and the tenant loader are optional: without them the service refuses
        // every event instead of guessing payload fields or a tenant.
        return new PaymentWebhookService(signatureVerifier, eventParserProvider.getIfAvailable(),
                tenantDetailsLoaderProvider.getIfAvailable(), eventLogHelper, invoiceHelper,
                billingService, dunningService,
                transactionTemplate(transactionTemplateProvider, transactionManagerProvider));
    }

    // ── Usage metering ───────────────────────────────────────────────────────

    @Bean
    @ConditionalOnMissingBean(UsageMeteringService.class)
    public UsageMeteringService usageMeteringService(
            UsageRecordDatastoreHelper usageHelper,
            ObjectProvider<TransactionTemplate> transactionTemplateProvider,
            ObjectProvider<PlatformTransactionManager> transactionManagerProvider) {
        return new UsageMeteringService(usageHelper,
                transactionTemplate(transactionTemplateProvider, transactionManagerProvider));
    }

    @Bean
    @ConditionalOnMissingBean(UsageInvoiceService.class)
    public UsageInvoiceService usageInvoiceService(
            UsageRecordDatastoreHelper usageHelper,
            InvoiceLineItemDatastoreHelper lineItemHelper,
            InvoiceDatastoreHelper invoiceHelper,
            TenantBillingService billingService,
            InvoiceNumberGenerator invoiceNumberGenerator,
            ObjectProvider<UsagePriceProvider> priceProvider,
            TaxCalculator taxCalculator,
            ObjectProvider<TaxRule> taxRule,
            TenantBillingProperties properties,
            ObjectProvider<TransactionTemplate> transactionTemplateProvider,
            ObjectProvider<PlatformTransactionManager> transactionManagerProvider) {
        return new UsageInvoiceService(usageHelper, lineItemHelper, invoiceHelper, billingService,
                invoiceNumberGenerator, priceProvider.getIfAvailable(), taxCalculator,
                taxRule.getIfAvailable(), properties.getRoundingMode(),
                transactionTemplate(transactionTemplateProvider, transactionManagerProvider));
    }

    // ── Scheduled jobs ───────────────────────────────────────────────────────

    @Bean
    @ConditionalOnMissingBean(BillingTenantDirectory.class)
    public BillingTenantDirectory billingTenantDirectory(
            ObjectProvider<EntityManagerFactory> entityManagerFactoryProvider) {
        // A missing EntityManagerFactory yields an empty directory (the jobs then do nothing)
        // rather than a tenant-scoped query, which would read the wrong schema.
        return new DefaultBillingTenantDirectory(entityManagerFactoryProvider.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean(SubscriptionRenewalJob.class)
    @ConditionalOnBean(JobLock.class)
    @ConditionalOnProperty(prefix = "holon.tenant.billing.renewal", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public SubscriptionRenewalJob subscriptionRenewalJob(
            BillingTenantDirectory tenantDirectory,
            JobLock jobLock,
            TenantBillingService billingService,
            DunningService dunningService,
            ObjectProvider<PaymentCollectionService> paymentCollectionServiceProvider,
            ObjectProvider<PlanPriceProvider> priceProvider,
            InvoiceNumberGenerator invoiceNumberGenerator,
            InvoiceDatastoreHelper invoiceHelper,
            TaxCalculator taxCalculator,
            ObjectProvider<TaxRule> taxRule,
            TenantBillingProperties properties,
            ObjectProvider<TransactionTemplate> transactionTemplateProvider,
            ObjectProvider<PlatformTransactionManager> transactionManagerProvider,
            ObjectProvider<JobRunRecorder> jobRunRecorderProvider) {
        TenantBillingProperties.Renewal renewal = properties.getRenewal();
        return new SubscriptionRenewalJob(tenantDirectory, jobLock, billingService, dunningService,
                paymentCollectionServiceProvider.getIfAvailable(), priceProvider.getIfAvailable(),
                invoiceNumberGenerator, invoiceHelper, taxCalculator, taxRule.getIfAvailable(),
                properties.getRoundingMode(), renewal.getPeriod(), renewal.getLease(),
                transactionTemplate(transactionTemplateProvider, transactionManagerProvider),
                jobRunRecorderProvider.getIfAvailable(JobRunRecorder::noop));
    }

    @Bean
    @ConditionalOnMissingBean(DunningJob.class)
    @ConditionalOnBean(JobLock.class)
    @ConditionalOnProperty(prefix = "holon.tenant.billing.dunning", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public DunningJob dunningJob(
            BillingTenantDirectory tenantDirectory,
            JobLock jobLock,
            DunningService dunningService,
            TenantBillingProperties properties,
            ObjectProvider<TransactionTemplate> transactionTemplateProvider,
            ObjectProvider<PlatformTransactionManager> transactionManagerProvider,
            ObjectProvider<JobRunRecorder> jobRunRecorderProvider) {
        return new DunningJob(tenantDirectory, jobLock, dunningService,
                properties.getDunning().getLease(),
                transactionTemplate(transactionTemplateProvider, transactionManagerProvider),
                jobRunRecorderProvider.getIfAvailable(JobRunRecorder::noop));
    }

    @Bean
    @ConditionalOnMissingBean(UsageReconciliationJob.class)
    @ConditionalOnBean(JobLock.class)
    @ConditionalOnProperty(prefix = "holon.tenant.billing.usage.reconciliation", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public UsageReconciliationJob usageReconciliationJob(
            BillingTenantDirectory tenantDirectory,
            JobLock jobLock,
            TenantBillingService billingService,
            UsageInvoiceService usageInvoiceService,
            UsageRecordDatastoreHelper usageHelper,
            InvoiceDatastoreHelper invoiceHelper,
            TenantBillingProperties properties,
            ObjectProvider<TransactionTemplate> transactionTemplateProvider,
            ObjectProvider<PlatformTransactionManager> transactionManagerProvider,
            ObjectProvider<JobRunRecorder> jobRunRecorderProvider) {
        return new UsageReconciliationJob(tenantDirectory, jobLock, billingService,
                usageInvoiceService, usageHelper, invoiceHelper,
                properties.getUsage().getReconciliation().getLease(),
                transactionTemplate(transactionTemplateProvider, transactionManagerProvider),
                jobRunRecorderProvider.getIfAvailable(JobRunRecorder::noop));
    }

    /**
     * Reuses the application's {@link TransactionTemplate} when it declares one (Spring Boot
     * contributes one whenever a single transaction manager exists), otherwise builds one from
     * the transaction manager. Returns {@code null} in a context with neither, which leaves the
     * services on the datastore's own transaction handling.
     */
    private static TransactionTemplate transactionTemplate(
            ObjectProvider<TransactionTemplate> transactionTemplateProvider,
            ObjectProvider<PlatformTransactionManager> transactionManagerProvider) {
        TransactionTemplate existing = transactionTemplateProvider.getIfAvailable();
        if (existing != null) {
            return existing;
        }
        PlatformTransactionManager transactionManager = transactionManagerProvider.getIfAvailable();
        return transactionManager != null ? new TransactionTemplate(transactionManager) : null;
    }
}

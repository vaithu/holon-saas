package com.holonplatform.multitenant.billing.config;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.multitenant.billing.SubscriptionLifecycleService;
import com.holonplatform.multitenant.billing.TenantBillingService;
import com.holonplatform.multitenant.billing.dunning.DunningPolicy;
import com.holonplatform.multitenant.billing.dunning.DunningService;
import com.holonplatform.multitenant.billing.invoicing.InvoiceNumberGenerator;
import com.holonplatform.multitenant.billing.internal.DatabaseInvoiceNumberGenerator;
import com.holonplatform.multitenant.billing.internal.DunningRecordDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.InvoiceLineItemDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.InvoiceNumberSequenceDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.PaymentProfileDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.UsageRecordDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.WebhookEventLogDatastoreHelper;
import com.holonplatform.multitenant.billing.metering.UsageInvoiceService;
import com.holonplatform.multitenant.billing.metering.UsageMeteringService;
import com.holonplatform.multitenant.billing.payment.PaymentCollectionService;
import com.holonplatform.multitenant.billing.payment.PaymentGateway;
import com.holonplatform.multitenant.billing.payment.SandboxPaymentGateway;
import com.holonplatform.multitenant.billing.schedule.BillingTenantDirectory;
import com.holonplatform.multitenant.billing.schedule.DunningJob;
import com.holonplatform.multitenant.billing.schedule.SubscriptionRenewalJob;
import com.holonplatform.multitenant.billing.schedule.UsageReconciliationJob;
import com.holonplatform.multitenant.billing.tax.TaxCalculator;
import com.holonplatform.multitenant.billing.tax.TaxRule;
import com.holonplatform.multitenant.billing.webhook.HmacWebhookSignatureVerifier;
import com.holonplatform.multitenant.billing.webhook.PaymentWebhookService;
import com.holonplatform.multitenant.billing.webhook.WebhookSignatureVerifier;
import com.holonplatform.multitenant.job.JobLock;
import com.holonplatform.multitenant.job.NoOpJobLock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;

import java.math.RoundingMode;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Integration tests for {@link TenantBillingMeteringAutoConfiguration}.
 *
 * <p>A mocked Holon {@link Datastore} stands in for the real one: the datastore helpers only store
 * the reference at construction, so the whole wiring can be exercised without a database. The
 * tests pin the fail-closed defaults that matter most: no gateway unless opted in, no webhook
 * beans without a provider id, no tax rule without a rate, and no scheduled job without a
 * {@link JobLock}.
 */
class TenantBillingMeteringAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    TenantBillingAutoConfiguration.class,
                    TenantBillingMeteringAutoConfiguration.class))
            .withUserConfiguration(DatastoreConfig.class);

    // ── Always-on wiring ─────────────────────────────────────────────────────

    @Test
    @DisplayName("registers every new datastore helper")
    void autoConfig_registersDatastoreHelpers() {
        contextRunner.run(ctx -> {
            assertThat(ctx).hasSingleBean(UsageRecordDatastoreHelper.class);
            assertThat(ctx).hasSingleBean(InvoiceLineItemDatastoreHelper.class);
            assertThat(ctx).hasSingleBean(InvoiceNumberSequenceDatastoreHelper.class);
            assertThat(ctx).hasSingleBean(WebhookEventLogDatastoreHelper.class);
            assertThat(ctx).hasSingleBean(PaymentProfileDatastoreHelper.class);
            assertThat(ctx).hasSingleBean(DunningRecordDatastoreHelper.class);
        });
    }

    @Test
    @DisplayName("registers the core billing services")
    void autoConfig_registersCoreServices() {
        contextRunner.run(ctx -> {
            assertThat(ctx).hasSingleBean(TenantBillingService.class);
            assertThat(ctx).hasSingleBean(TaxCalculator.class);
            assertThat(ctx).hasSingleBean(PaymentCollectionService.class);
            assertThat(ctx).hasSingleBean(DunningPolicy.class);
            assertThat(ctx).hasSingleBean(DunningService.class);
            assertThat(ctx).hasSingleBean(SubscriptionLifecycleService.class);
            assertThat(ctx).hasSingleBean(UsageMeteringService.class);
            assertThat(ctx).hasSingleBean(UsageInvoiceService.class);
            assertThat(ctx.getBean(InvoiceNumberGenerator.class))
                    .isInstanceOf(DatabaseInvoiceNumberGenerator.class);
        });
    }

    @Test
    @DisplayName("the tenant directory yields no tenants when there is no EntityManagerFactory")
    void autoConfig_tenantDirectory_isEmptyWithoutJpa() {
        contextRunner.run(ctx -> {
            BillingTenantDirectory directory = ctx.getBean(BillingTenantDirectory.class);
            assertThat(directory.listTenants()).isEmpty();
        });
    }

    // ── Payment gateway: opt-in sandbox only ─────────────────────────────────

    @Test
    @DisplayName("registers no PaymentGateway by default: charges fail closed as NOT_CONFIGURED")
    void autoConfig_noPaymentGatewayByDefault() {
        contextRunner.run(ctx -> {
            assertThat(ctx).doesNotHaveBean(PaymentGateway.class);
            assertThat(ctx.getBean(PaymentCollectionService.class).isPaymentGatewayConfigured()).isFalse();
        });
    }

    @Test
    @DisplayName("registers the sandbox gateway only when holon.tenant.billing.payment.sandbox-enabled=true")
    void autoConfig_registersSandboxGatewayWhenOptedIn() {
        contextRunner
                .withPropertyValues("holon.tenant.billing.payment.sandbox-enabled=true")
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(PaymentGateway.class);
                    assertThat(ctx.getBean(PaymentGateway.class))
                            .isInstanceOf(SandboxPaymentGateway.class);
                    assertThat(ctx.getBean(PaymentCollectionService.class)
                            .isPaymentGatewayConfigured()).isTrue();
                });
    }

    @Test
    @DisplayName("backs off the sandbox gateway when the application supplies its own")
    void autoConfig_backsOffSandboxGatewayWhenCustomPresent() {
        contextRunner
                .withPropertyValues("holon.tenant.billing.payment.sandbox-enabled=true")
                .withUserConfiguration(CustomPaymentGatewayConfig.class)
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(PaymentGateway.class);
                    assertThat(ctx.getBean(PaymentGateway.class).providerId()).isEqualTo("custom");
                });
    }

    // ── Webhooks: no provider id, no beans ───────────────────────────────────

    @Test
    @DisplayName("registers no webhook beans until a provider id is configured")
    void autoConfig_noWebhookBeansWithoutProviderId() {
        contextRunner.run(ctx -> {
            assertThat(ctx).doesNotHaveBean(WebhookSignatureVerifier.class);
            assertThat(ctx).doesNotHaveBean(PaymentWebhookService.class);
        });
    }

    @Test
    @DisplayName("registers the HMAC verifier and webhook service when a provider id is configured")
    void autoConfig_registersWebhookBeansWhenProviderConfigured() {
        contextRunner
                .withPropertyValues(
                        "holon.tenant.billing.webhook.provider-id=stripe",
                        "holon.tenant.billing.webhook.secret=whsec_test")
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(WebhookSignatureVerifier.class);
                    assertThat(ctx.getBean(WebhookSignatureVerifier.class))
                            .isInstanceOf(HmacWebhookSignatureVerifier.class);
                    assertThat(ctx).hasSingleBean(PaymentWebhookService.class);
                });
    }

    @Test
    @DisplayName("a configured provider id with a blank secret still registers a verifier that fails closed")
    void autoConfig_blankWebhookSecret_failsClosedAtRuntime() {
        contextRunner
                .withPropertyValues("holon.tenant.billing.webhook.provider-id=stripe")
                .run(ctx -> {
                    WebhookSignatureVerifier verifier = ctx.getBean(WebhookSignatureVerifier.class);
                    assertThat(verifier.verify(
                            new com.holonplatform.multitenant.billing.webhook.PaymentWebhookRequest(
                                    "stripe", "{}", java.util.Map.of("X-Signature", "sha256=deadbeef",
                                            "X-Timestamp", "0")))).isFalse();
                });
    }

    // ── Tax: no rate means no tax ────────────────────────────────────────────

    @Test
    @DisplayName("registers no TaxRule unless a rate is configured")
    void autoConfig_noTaxRuleWithoutRate() {
        contextRunner.run(ctx -> assertThat(ctx).doesNotHaveBean(TaxRule.class));
    }

    @Test
    @DisplayName("registers a TaxRule when a rate is configured, inheriting the global rounding mode")
    void autoConfig_registersTaxRuleWhenRateConfigured() {
        contextRunner
                .withPropertyValues(
                        "holon.tenant.billing.tax.name=GST",
                        "holon.tenant.billing.tax.rate=0.20",
                        "holon.tenant.billing.tax.scale=2",
                        "holon.tenant.billing.rounding-mode=HALF_DOWN")
                .run(ctx -> {
                    TaxRule rule = ctx.getBean(TaxRule.class);
                    assertThat(rule.name()).isEqualTo("GST");
                    assertThat(rule.rate()).isEqualByComparingTo("0.20");
                    assertThat(rule.scale()).isEqualTo(2);
                    assertThat(rule.roundingMode()).isEqualTo(RoundingMode.HALF_DOWN);
                });
    }

    // ── Invoice numbering: custom generator wins ─────────────────────────────

    @Test
    @DisplayName("backs off the database invoice number generator when the application supplies one")
    void autoConfig_backsOffInvoiceNumberGenerator() {
        contextRunner
                .withUserConfiguration(CustomInvoiceNumberGeneratorConfig.class)
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(InvoiceNumberGenerator.class);
                    assertThat(ctx.getBean(InvoiceNumberGenerator.class).nextInvoiceNumber("acme"))
                            .isEqualTo("CUSTOM-000001");
                });
    }

    // ── Scheduling: JobLock is mandatory ─────────────────────────────────────

    @Test
    @DisplayName("registers no scheduled job without a JobLock bean")
    void autoConfig_noJobsWithoutJobLock() {
        contextRunner.run(ctx -> {
            assertThat(ctx).doesNotHaveBean(SubscriptionRenewalJob.class);
            assertThat(ctx).doesNotHaveBean(DunningJob.class);
            assertThat(ctx).doesNotHaveBean(UsageReconciliationJob.class);
        });
    }

    @Test
    @DisplayName("registers the renewal, dunning and reconciliation jobs when a JobLock exists")
    void autoConfig_registersJobsWhenJobLockPresent() {
        contextRunner
                .withUserConfiguration(JobLockConfig.class)
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(SubscriptionRenewalJob.class);
                    assertThat(ctx).hasSingleBean(DunningJob.class);
                    assertThat(ctx).hasSingleBean(UsageReconciliationJob.class);
                });
    }

    @Test
    @DisplayName("each job can be switched off individually")
    void autoConfig_jobsCanBeDisabledIndividually() {
        contextRunner
                .withUserConfiguration(JobLockConfig.class)
                .withPropertyValues(
                        "holon.tenant.billing.renewal.enabled=false",
                        "holon.tenant.billing.usage.reconciliation.enabled=false")
                .run(ctx -> {
                    assertThat(ctx).doesNotHaveBean(SubscriptionRenewalJob.class);
                    assertThat(ctx).doesNotHaveBean(UsageReconciliationJob.class);
                    assertThat(ctx).hasSingleBean(DunningJob.class);
                });
    }

    @Test
    @DisplayName("dunning policy properties configure the retry schedule and grace period")
    void autoConfig_dunningPolicyPropertiesAreBound() {
        contextRunner
                .withPropertyValues(
                        "holon.tenant.billing.dunning.retry-schedule=2d,4d",
                        "holon.tenant.billing.dunning.grace-period=3d")
                .run(ctx -> {
                    DunningPolicy policy = ctx.getBean(DunningPolicy.class);
                    assertThat(policy.retrySchedule())
                            .containsExactly(Duration.ofDays(2), Duration.ofDays(4));
                    assertThat(policy.gracePeriod()).isEqualTo(Duration.ofDays(3));
                });
    }

    // ── Support configurations ───────────────────────────────────────────────

    /** Stands in for the real Holon {@code Datastore} bean the helpers require. */
    static class DatastoreConfig {

        @Bean
        Datastore datastore() {
            return mock(Datastore.class);
        }
    }

    static class JobLockConfig {

        @Bean
        JobLock jobLock() {
            return new NoOpJobLock();
        }
    }

    static class CustomPaymentGatewayConfig {

        @Bean
        PaymentGateway paymentGateway() {
            return new PaymentGateway() {

                @Override
                public String providerId() {
                    return "custom";
                }

                @Override
                public com.holonplatform.multitenant.billing.payment.PaymentCustomer createCustomer(
                        com.holonplatform.multitenant.billing.payment.CreateCustomerRequest request) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public com.holonplatform.multitenant.billing.payment.PaymentMethod attachPaymentMethod(
                        com.holonplatform.multitenant.billing.payment.AttachPaymentMethodRequest request) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public com.holonplatform.multitenant.billing.payment.ChargeResult charge(
                        com.holonplatform.multitenant.billing.payment.ChargeRequest request) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public com.holonplatform.multitenant.billing.payment.RefundResult refund(
                        com.holonplatform.multitenant.billing.payment.RefundRequest request) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public void cancelSubscription(String externalSubscriptionRef) {
                    throw new UnsupportedOperationException();
                }
            };
        }
    }

    static class CustomInvoiceNumberGeneratorConfig {

        @Bean
        InvoiceNumberGenerator invoiceNumberGenerator() {
            return tenantId -> "CUSTOM-000001";
        }
    }
}

package com.holonplatform.multitenant.billing.config;

import com.holonplatform.multitenant.config.ConfigurationChecks;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Configuration for the billing &amp; monetisation slice: payment gateway opt-in, inbound
 * webhook verification, tax/invoice numbering, and the scheduled renewal, dunning and usage
 * reconciliation jobs.
 *
 * <p>Prefix: {@code holon.tenant.billing}.
 *
 * <h2>Fail-closed defaults</h2>
 * <ul>
 *   <li>No payment gateway is registered unless {@code payment.sandbox-enabled=true}. Without a
 *       gateway every charge attempt resolves to {@code NOT_CONFIGURED} and leaves invoices
 *       unpaid — the framework never invents a successful payment.</li>
 *   <li>No webhook verification bean is registered unless {@code webhook.provider-id} is set;
 *       a configured {@code webhook.secret} that is blank makes every signature check fail.</li>
 *   <li>No tax is applied unless {@code tax.rate} is configured. A missing rate is never
 *       replaced by an invented one.</li>
 *   <li>Plan and usage <em>prices</em> are not configured here: they must be supplied by
 *       {@code PlanPriceProvider} / {@code UsagePriceProvider} beans. A missing price fails the
 *       operation rather than billing zero.</li>
 * </ul>
 *
 * <h2>Scheduling</h2>
 * <p>The three scheduled jobs are registered by default (safe to enable on every instance: each
 * run first acquires its cluster-wide {@code JobLock}) and can be switched off individually with
 * their {@code *.enabled=false} properties.
 */
@ConfigurationProperties(prefix = "holon.tenant.billing")
public class TenantBillingProperties implements InitializingBean {

    /**
     * Rounding mode applied to every money calculation that does not carry its own
     * ({@code SubscriptionLifecycleService}, usage line amounts, invoice totals). Default
     * {@link RoundingMode#HALF_UP}. Explicit because {@code BigDecimal} division without a mode
     * is not: proration and metering both divide.
     */
    private RoundingMode roundingMode = RoundingMode.HALF_UP;

    private final Payment payment = new Payment();
    private final Webhook webhook = new Webhook();
    private final Invoice invoice = new Invoice();
    private final Tax tax = new Tax();
    private final Renewal renewal = new Renewal();
    private final Dunning dunning = new Dunning();
    private final Usage usage = new Usage();

    public RoundingMode getRoundingMode() {
        return roundingMode;
    }

    public void setRoundingMode(RoundingMode roundingMode) {
        this.roundingMode = Objects.requireNonNull(roundingMode, "roundingMode must not be null");
    }

    public Payment getPayment() {
        return payment;
    }

    public Webhook getWebhook() {
        return webhook;
    }

    public Invoice getInvoice() {
        return invoice;
    }

    public Tax getTax() {
        return tax;
    }

    public Renewal getRenewal() {
        return renewal;
    }

    public Dunning getDunning() {
        return dunning;
    }

    public Usage getUsage() {
        return usage;
    }

    /**
     * Fails startup when a bound value cannot work.
     *
     * <p>The setters already reject the values that are wrong by construction (a non-positive
     * padding, lease, period or grace period, a null rounding mode). What they cannot see is the
     * configuration that would silently produce wrong money or wrong scheduling:
     * <ul>
     *   <li>a tax rate outside 0..1 — the property is a fraction, so {@code 20} would charge 2000%;</li>
     *   <li>a negative tax scale, which {@code BigDecimal} accepts and no currency does;</li>
     *   <li>a blank signature header while a webhook provider is configured, which rejects every
     *       inbound event with no explanation;</li>
     *   <li>a job interval of zero or less while the job is enabled, which the scheduler refuses —
     *       at startup rather than at the first run.</li>
     * </ul>
     *
     * <p>A blank {@code webhook.secret} is deliberately not an error: with no secret every signature
     * check fails closed, which is the documented behaviour of a deployment that has not finished
     * configuring its provider.
     */
    public void validate() {
        ConfigurationChecks.requireNotNull(roundingMode, "holon.tenant.billing.rounding-mode");
        if (webhook.getProviderId() != null && !webhook.getProviderId().isBlank()) {
            ConfigurationChecks.requireNotBlank(webhook.getSignatureHeader(),
                    "holon.tenant.billing.webhook.signature-header");
        }
        ConfigurationChecks.requireNotNegative(tax.getScale(), "holon.tenant.billing.tax.scale");
        if (tax.getRate() != null) {
            ConfigurationChecks.require(tax.getRate().signum() >= 0
                            && tax.getRate().compareTo(BigDecimal.ONE) <= 0,
                    "holon.tenant.billing.tax.rate",
                    "must be a fraction between 0 and 1 (0.20 means 20%)", tax.getRate());
        }
        if (renewal.isEnabled()) {
            ConfigurationChecks.requirePositive(renewal.getIntervalMs(), "holon.tenant.billing.renewal.interval-ms");
            ConfigurationChecks.requireNotNegative(renewal.getInitialDelayMs(),
                    "holon.tenant.billing.renewal.initial-delay-ms");
        }
        if (dunning.isEnabled()) {
            ConfigurationChecks.requirePositive(dunning.getIntervalMs(), "holon.tenant.billing.dunning.interval-ms");
            ConfigurationChecks.requireNotNegative(dunning.getInitialDelayMs(),
                    "holon.tenant.billing.dunning.initial-delay-ms");
            ConfigurationChecks.requireNotNull(dunning.getRetrySchedule(),
                    "holon.tenant.billing.dunning.retry-schedule");
            for (Duration offset : dunning.getRetrySchedule()) {
                ConfigurationChecks.requireNotNegative(offset, "holon.tenant.billing.dunning.retry-schedule");
            }
        }
        if (usage.getReconciliation().isEnabled()) {
            ConfigurationChecks.requirePositive(usage.getReconciliation().getIntervalMs(),
                    "holon.tenant.billing.usage.reconciliation.interval-ms");
            ConfigurationChecks.requireNotNegative(usage.getReconciliation().getInitialDelayMs(),
                    "holon.tenant.billing.usage.reconciliation.initial-delay-ms");
        }
    }

    @Override
    public void afterPropertiesSet() {
        validate();
    }

    /**
     * Payment gateway selection. Only the in-memory sandbox can be registered by the framework;
     * a real provider is an application-supplied {@code PaymentGateway} bean.
     */
    public static class Payment {

        /**
         * Registers the {@code SandboxPaymentGateway} bean. Default {@code false}: the sandbox
         * accepts every charge, so it must never be active by accident in a real deployment.
         * Any production use requires the application to provide its own {@code PaymentGateway}.
         */
        private boolean sandboxEnabled = false;

        public boolean isSandboxEnabled() {
            return sandboxEnabled;
        }

        public void setSandboxEnabled(boolean sandboxEnabled) {
            this.sandboxEnabled = sandboxEnabled;
        }
    }

    /**
     * Inbound webhook verification. No verifier or webhook service bean is registered unless
     * {@link #providerId} is configured — an application that receives no webhooks pays nothing
     * for the feature, and one that does must say which provider it accepts events from.
     */
    public static class Webhook {

        /** Provider id accepted by the HMAC verifier. Unset: no webhook beans are registered. */
        private String providerId;

        /**
         * Shared HMAC-SHA256 secret. A blank or null secret makes every verification fail
         * closed; there is no default and none is generated.
         */
        private String secret;

        /** Header carrying the signature. Default {@code X-Signature}. */
        private String signatureHeader = "X-Signature";

        /** Prefix the signature header value must carry. Default {@code sha256=}. */
        private String signaturePrefix = "sha256=";

        /**
         * Header carrying the signing timestamp. Default {@code X-Timestamp}. Set to an empty
         * value to disable timestamp replay protection entirely — that is an explicit opt-out
         * and means a captured request can be replayed (the persisted event-id dedup still stops
         * a replay of an event that was already processed).
         */
        private String timestampHeader = "X-Timestamp";

        /** Allowed clock skew between signed timestamp and receipt. Default 5 minutes. */
        private Duration tolerance = Duration.ofMinutes(5);

        public String getProviderId() {
            return providerId;
        }

        public void setProviderId(String providerId) {
            this.providerId = providerId;
        }

        public String getSecret() {
            return secret;
        }

        public void setSecret(String secret) {
            this.secret = secret;
        }

        public String getSignatureHeader() {
            return signatureHeader;
        }

        public void setSignatureHeader(String signatureHeader) {
            this.signatureHeader = Objects.requireNonNull(signatureHeader,
                    "signatureHeader must not be null");
        }

        public String getSignaturePrefix() {
            return signaturePrefix;
        }

        public void setSignaturePrefix(String signaturePrefix) {
            this.signaturePrefix = Objects.requireNonNull(signaturePrefix,
                    "signaturePrefix must not be null");
        }

        public String getTimestampHeader() {
            return timestampHeader;
        }

        public void setTimestampHeader(String timestampHeader) {
            this.timestampHeader = timestampHeader;
        }

        public Duration getTolerance() {
            return tolerance;
        }

        public void setTolerance(Duration tolerance) {
            this.tolerance = Objects.requireNonNull(tolerance, "tolerance must not be null");
            if (tolerance.isNegative()) {
                throw new IllegalArgumentException("tolerance must not be negative");
            }
            this.tolerance = tolerance;
        }
    }

    /**
     * Invoice numbering. Numbers are allocated from the tenant schema
     * ({@code tenant_billing_invoice_sequence}) inside the invoice's own transaction, so they
     * are per-tenant and gap-free: a rolled back invoice rolls back its number.
     */
    public static class Invoice {

        /** Prefix prepended to the sequence value. Default {@code INV-}. */
        private String prefix = "INV-";

        /** Zero-padded width of the sequence value. Default 6. */
        private int padding = 6;

        public String getPrefix() {
            return prefix;
        }

        public void setPrefix(String prefix) {
            this.prefix = Objects.requireNonNull(prefix, "prefix must not be null");
        }

        public int getPadding() {
            return padding;
        }

        public void setPadding(int padding) {
            if (padding < 1) {
                throw new IllegalArgumentException("padding must be at least 1");
            }
            this.padding = padding;
        }
    }

    /**
     * Tax applied to usage invoice lines and renewal invoices.
     *
     * <p>No {@code TaxRule} bean is registered unless {@link #rate} is configured; a blank rate
     * means "no tax" and no rate is invented.
     */
    public static class Tax {

        /** Human-readable rule name used in logs and tax breakdowns. Default {@code Tax}. */
        private String name = "Tax";

        /** Tax rate as a fraction (e.g. {@code 0.20} for 20%). Unset: no tax is applied. */
        private BigDecimal rate;

        /** Decimal scale of the computed tax amount. Default 2 (minor currency units). */
        private int scale = 2;

        /**
         * Rounding mode for the tax amount. Default {@code null}: inherit
         * {@code holon.tenant.billing.rounding-mode}.
         */
        private RoundingMode roundingMode;

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = Objects.requireNonNull(name, "name must not be null");
        }

        public BigDecimal getRate() {
            return rate;
        }

        public void setRate(BigDecimal rate) {
            this.rate = rate;
        }

        public int getScale() {
            return scale;
        }

        public void setScale(int scale) {
            this.scale = scale;
        }

        public RoundingMode getRoundingMode() {
            return roundingMode;
        }

        public void setRoundingMode(RoundingMode roundingMode) {
            this.roundingMode = roundingMode;
        }
    }

    /**
     * Scheduled subscription renewal/expiry job ({@code SubscriptionRenewalJob}).
     */
    public static class Renewal {

        /** Register the job bean (and therefore its schedule). Default {@code true}. */
        private boolean enabled = true;

        /** Fixed delay between runs, in milliseconds. Default 1 hour. */
        private long intervalMs = 3_600_000L;

        /** Delay before the first run, in milliseconds. Default 1 minute. */
        private long initialDelayMs = 60_000L;

        /** Job-lock lease for one run. Default 10 minutes. */
        private Duration lease = Duration.ofMinutes(10);

        /**
         * Length of the billing period added on renewal. Default 30 days. Subscriptions are
         * created without a period length, so renewal needs one; it is configuration, not a
         * hidden constant.
         */
        private Duration period = Duration.ofDays(30);

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public long getIntervalMs() {
            return intervalMs;
        }

        public void setIntervalMs(long intervalMs) {
            this.intervalMs = intervalMs;
        }

        public long getInitialDelayMs() {
            return initialDelayMs;
        }

        public void setInitialDelayMs(long initialDelayMs) {
            this.initialDelayMs = initialDelayMs;
        }

        public Duration getLease() {
            return lease;
        }

        public void setLease(Duration lease) {
            this.lease = Objects.requireNonNull(lease, "lease must not be null");
            if (lease.isZero() || lease.isNegative()) {
                throw new IllegalArgumentException("lease must be strictly positive");
            }
            this.lease = lease;
        }

        public Duration getPeriod() {
            return period;
        }

        public void setPeriod(Duration period) {
            this.period = Objects.requireNonNull(period, "period must not be null");
            if (period.isZero() || period.isNegative()) {
                throw new IllegalArgumentException("period must be strictly positive");
            }
            this.period = period;
        }
    }

    /**
     * Dunning retry schedule and the scheduled dunning job ({@code DunningJob}).
     */
    public static class Dunning {

        /** Register the job bean (and therefore its schedule). Default {@code true}. */
        private boolean enabled = true;

        /** Fixed delay between runs, in milliseconds. Default 15 minutes. */
        private long intervalMs = 900_000L;

        /** Delay before the first run, in milliseconds. Default 1 minute. */
        private long initialDelayMs = 60_000L;

        /** Job-lock lease for one run. Default 10 minutes. */
        private Duration lease = Duration.ofMinutes(10);

        /**
         * Retry offsets from the first failure (or from the previous retry). Default 1, 3 and
         * 5 days. After the last entry the case enters the grace period.
         */
        private List<Duration> retrySchedule = new ArrayList<>(
                List.of(Duration.ofDays(1), Duration.ofDays(3), Duration.ofDays(5)));

        /** Grace period after the retry schedule is exhausted. Default 7 days. */
        private Duration gracePeriod = Duration.ofDays(7);

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public long getIntervalMs() {
            return intervalMs;
        }

        public void setIntervalMs(long intervalMs) {
            this.intervalMs = intervalMs;
        }

        public long getInitialDelayMs() {
            return initialDelayMs;
        }

        public void setInitialDelayMs(long initialDelayMs) {
            this.initialDelayMs = initialDelayMs;
        }

        public Duration getLease() {
            return lease;
        }

        public void setLease(Duration lease) {
            this.lease = Objects.requireNonNull(lease, "lease must not be null");
            if (lease.isZero() || lease.isNegative()) {
                throw new IllegalArgumentException("lease must be strictly positive");
            }
            this.lease = lease;
        }

        public List<Duration> getRetrySchedule() {
            return retrySchedule;
        }

        public void setRetrySchedule(List<Duration> retrySchedule) {
            this.retrySchedule = Objects.requireNonNull(retrySchedule,
                    "retrySchedule must not be null");
        }

        public Duration getGracePeriod() {
            return gracePeriod;
        }

        public void setGracePeriod(Duration gracePeriod) {
            this.gracePeriod = Objects.requireNonNull(gracePeriod, "gracePeriod must not be null");
            if (gracePeriod.isZero() || gracePeriod.isNegative()) {
                throw new IllegalArgumentException("gracePeriod must be strictly positive");
            }
            this.gracePeriod = gracePeriod;
        }
    }

    /**
     * Usage metering reconciliation job ({@code UsageReconciliationJob}).
     */
    public static class Usage {

        private final Reconciliation reconciliation = new Reconciliation();

        public Reconciliation getReconciliation() {
            return reconciliation;
        }

        public static class Reconciliation {

            /** Register the job bean (and therefore its schedule). Default {@code true}. */
            private boolean enabled = true;

            /** Fixed delay between runs, in milliseconds. Default 1 hour. */
            private long intervalMs = 3_600_000L;

            /** Delay before the first run, in milliseconds. Default 2 minutes. */
            private long initialDelayMs = 120_000L;

            /** Job-lock lease for one run. Default 10 minutes. */
            private Duration lease = Duration.ofMinutes(10);

            public boolean isEnabled() {
                return enabled;
            }

            public void setEnabled(boolean enabled) {
                this.enabled = enabled;
            }

            public long getIntervalMs() {
                return intervalMs;
            }

            public void setIntervalMs(long intervalMs) {
                this.intervalMs = intervalMs;
            }

            public long getInitialDelayMs() {
                return initialDelayMs;
            }

            public void setInitialDelayMs(long initialDelayMs) {
                this.initialDelayMs = initialDelayMs;
            }

            public Duration getLease() {
                return lease;
            }

            public void setLease(Duration lease) {
                this.lease = Objects.requireNonNull(lease, "lease must not be null");
                if (lease.isZero() || lease.isNegative()) {
                    throw new IllegalArgumentException("lease must be strictly positive");
                }
                this.lease = lease;
            }
        }
    }
}

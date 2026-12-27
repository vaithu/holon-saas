package com.holonplatform.multitenant.billing.payment;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.billing.Invoice;
import com.holonplatform.multitenant.billing.PaymentProfile;
import com.holonplatform.multitenant.billing.TenantBillingException;
import com.holonplatform.multitenant.billing.TenantBillingService;
import com.holonplatform.multitenant.billing.internal.DatastoreConstraintUtils;
import com.holonplatform.multitenant.billing.internal.InvoiceDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.PaymentProfileDatastoreHelper;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Orchestrates the payment-gateway SPI against local billing state: registering a tenant's
 * provider customer, attaching a payment method, and charging/settling invoices.
 *
 * <h2>Money is never guessed</h2>
 * <ul>
 *   <li>An invoice is marked {@code PAID} only when the gateway returns
 *       {@link ChargeStatus#SUCCEEDED} <em>and</em> the returned amount, currency and charge
 *       reference match the invoice. Anything else — decline, pending, unknown, exception,
 *       mismatched echo — leaves the invoice unpaid.</li>
 *   <li>When no gateway or payment method is configured the result is
 *       {@link PaymentAttemptOutcome#NOT_CONFIGURED}; nothing is charged and nothing is
 *       settled. The sandbox gateway is only registered by opting in
 *       ({@code holon.tenant.billing.payment.sandbox-enabled=true}).</li>
 *   <li>The charge idempotency key defaults to the invoice id, so retrying a charge for the same
 *       invoice reuses the provider-side key and cannot double-charge.</li>
 * </ul>
 *
 * <h2>Authorization</h2>
 * <p>Registering a customer, attaching a payment method, charging an invoice and refunding are
 * money-moving writes and carry {@code @RequiresPermission({"BILLING_MANAGE", "ADMIN"})}. The
 * renewal job and dunning retries charge with no human principal and therefore run inside
 * {@link com.holonplatform.multitenant.permissions.SystemPermissionContext}.</p>
 *
 * <p>All tenant-scoped methods validate the caller-supplied tenant against the bound
 * {@link TenantContext}. The gateway dependency is optional: the service is constructed even
 * without one so callers get a clear {@code NOT_CONFIGURED} refusal instead of a missing bean.
 */
public class PaymentCollectionService {

    private static final Logger log = LoggerFactory.getLogger(PaymentCollectionService.class);

    private final PaymentProfileDatastoreHelper profileHelper;
    private final InvoiceDatastoreHelper invoiceHelper;
    private final TenantBillingService billingService;
    /** {@code null} when no {@link PaymentGateway} bean is configured — all charges fail closed. */
    private final PaymentGateway gateway;
    /** {@code null} in unit tests; production auto-configuration supplies one. */
    private final TransactionTemplate transactionTemplate;

    public PaymentCollectionService(PaymentProfileDatastoreHelper profileHelper,
            InvoiceDatastoreHelper invoiceHelper, TenantBillingService billingService,
            PaymentGateway gateway, TransactionTemplate transactionTemplate) {
        this.profileHelper = Objects.requireNonNull(profileHelper, "profileHelper must not be null");
        this.invoiceHelper = Objects.requireNonNull(invoiceHelper, "invoiceHelper must not be null");
        this.billingService = Objects.requireNonNull(billingService, "billingService must not be null");
        this.gateway = gateway;
        this.transactionTemplate = transactionTemplate;
    }

    /** Returns {@code true} when a gateway is configured. */
    public boolean isPaymentGatewayConfigured() {
        return gateway != null;
    }

    /**
     * Creates (or returns the existing) provider customer for the tenant and persists the
     * opaque provider reference as the tenant's payment profile.
     *
     * <p>If the tenant already has a profile for a <em>different</em> provider the call is
     * refused rather than creating a second customer at another provider.
     *
     * @param tenantId tenant; must not be null
     * @param email    customer email, may be null
     * @param name     customer name, may be null
     * @return the stored payment profile
     * @throws PaymentGatewayException  when no gateway is configured or the provider refuses
     * @throws TenantBillingException   on tenant mismatch or profile persistence failure
     */
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public PaymentProfile registerCustomer(String tenantId, String email, String name) {
        requireTenant(tenantId);
        PaymentGateway gateway = requireGateway();
        return inTransaction(() -> {
            Optional<PaymentProfile> existing = profileHelper.findByTenantId(tenantId);
            if (existing.isPresent()) {
                PaymentProfile profile = existing.get();
                if (!gateway.providerId().equals(profile.providerId())) {
                    throw new PaymentGatewayException("Tenant '" + tenantId
                            + "' already has a payment profile for provider '" + profile.providerId()
                            + "'; refusing to create a customer with provider '" + gateway.providerId() + "'");
                }
                return profile;
            }
            PaymentCustomer customer = gateway.createCustomer(new CreateCustomerRequest(tenantId, email, name));
            if (customer == null || customer.customerRef().isBlank()
                    || !gateway.providerId().equals(customer.providerId())) {
                throw new PaymentGatewayException("Payment gateway returned an invalid customer reference");
            }
            PaymentProfile profile = new PaymentProfile(tenantId, gateway.providerId(),
                    customer.customerRef(), null, null, null, null, null, Instant.now());
            try {
                PaymentProfile stored = profileHelper.insert(profile);
                log.info("Registered payment customer for tenant '{}' with provider '{}'",
                        tenantId, gateway.providerId());
                return stored;
            } catch (RuntimeException ex) {
                if (DatastoreConstraintUtils.isConstraintViolation(ex)) {
                    Optional<PaymentProfile> raced = profileHelper.findByTenantId(tenantId);
                    if (raced.isPresent()) {
                        return raced.get();
                    }
                }
                throw ex;
            }
        });
    }

    /**
     * Attaches a tokenised payment method to the tenant's provider customer and stores it as the
     * default method used for invoice charges.
     *
     * @param tenantId                  tenant; must not be null
     * @param providerPaymentMethodToken opaque provider token (never raw card data)
     * @param type                      payment method type
     * @param last4                     last four digits for display, may be null
     * @param expMonth                  expiry month (0 when unknown)
     * @param expYear                   expiry year (0 when unknown)
     * @return the updated payment profile
     */
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public PaymentProfile attachPaymentMethod(String tenantId, String providerPaymentMethodToken,
            PaymentMethodType type, String last4, int expMonth, int expYear) {
        requireTenant(tenantId);
        PaymentGateway gateway = requireGateway();
        return inTransaction(() -> {
            PaymentProfile profile = profileHelper.findByTenantId(tenantId)
                    .orElseThrow(() -> new PaymentGatewayException(
                            "No payment profile for tenant '" + tenantId + "'; register the customer first"));
            if (!gateway.providerId().equals(profile.providerId())) {
                throw new PaymentGatewayException("Payment profile for tenant '" + tenantId
                        + "' belongs to provider '" + profile.providerId()
                        + "', not the configured provider '" + gateway.providerId() + "'");
            }
            PaymentMethod method = gateway.attachPaymentMethod(new AttachPaymentMethodRequest(
                    profile.customerRef(), providerPaymentMethodToken, type, last4, expMonth, expYear));
            if (method == null || method.paymentMethodRef().isBlank()
                    || !profile.customerRef().equals(method.customerRef())) {
                throw new PaymentGatewayException("Payment gateway returned an invalid payment method reference");
            }
            PaymentProfile updated = profile.withPaymentMethod(method.paymentMethodRef(), method.type(),
                    method.last4(), Integer.valueOf(method.expMonth()), Integer.valueOf(method.expYear()),
                    Instant.now());
            long affected = profileHelper.update(updated);
            if (affected == 0) {
                throw new TenantBillingException(tenantId,
                        "Payment profile for tenant '" + tenantId + "' disappeared while attaching a method");
            }
            log.info("Attached payment method for tenant '{}' (type {}, last4 {})",
                    tenantId, method.type(), method.last4());
            return updated;
        });
    }

    /** Returns the tenant's stored payment profile, if any. */
    public Optional<PaymentProfile> findProfile(String tenantId) {
        requireTenant(tenantId);
        return profileHelper.findByTenantId(tenantId);
    }

    /**
     * Attempts to pay an open invoice using the tenant's default payment method.
     *
     * <p>Never marks an invoice paid on anything but a verified confirmed charge (or a
     * zero-amount invoice, which needs no payment). A gateway exception is downgraded to
     * {@link PaymentAttemptOutcome#UNKNOWN} — the invoice stays unpaid and the caller should retry
     * later with the same idempotency key.
     *
     * @param tenantId       tenant; must not be null
     * @param invoiceId      invoice to pay; must not be null
     * @param idempotencyKey provider idempotency key; when null/blank the invoice id is used
     * @return attempt result; never null
     */
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public PaymentAttemptResult payInvoice(String tenantId, String invoiceId, String idempotencyKey) {
        requireTenant(tenantId);
        Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        Invoice invoice = invoiceHelper.findById(invoiceId)
                .orElseThrow(() -> new TenantBillingException(tenantId,
                        "No invoice '" + invoiceId + "' found for tenant '" + tenantId + "'"));
        if (!invoice.tenantId().equals(tenantId)) {
            throw new TenantBillingException(tenantId,
                    "Invoice '" + invoiceId + "' belongs to another tenant; refusing to charge it");
        }
        if (invoice.isPaid()) {
            return new PaymentAttemptResult(PaymentAttemptOutcome.ALREADY_PAID, invoiceId, null,
                    "Invoice is already paid");
        }
        if (invoice.amountDue() == null || invoice.amountDue().signum() < 0) {
            return new PaymentAttemptResult(PaymentAttemptOutcome.NOT_CHARGEABLE, invoiceId, null,
                    "Invoice amount is negative; credits are not charged");
        }
        if (invoice.amountDue().signum() == 0) {
            // Zero due: nothing to charge; settling it does not move money or guess anything.
            billingService.markInvoicePaid(tenantId, invoiceId, Instant.now());
            return new PaymentAttemptResult(PaymentAttemptOutcome.SETTLED, invoiceId, null,
                    "Zero-amount invoice settled without a charge");
        }
        if (gateway == null) {
            return new PaymentAttemptResult(PaymentAttemptOutcome.NOT_CONFIGURED, invoiceId, null,
                    "No PaymentGateway configured; refusing to charge invoice");
        }
        Optional<PaymentProfile> profileOpt = profileHelper.findByTenantId(tenantId);
        if (profileOpt.isEmpty() || profileOpt.get().paymentMethodRef() == null
                || profileOpt.get().paymentMethodRef().isBlank()) {
            return new PaymentAttemptResult(PaymentAttemptOutcome.NOT_CONFIGURED, invoiceId, null,
                    "No payment method attached for tenant; refusing to charge invoice");
        }
        PaymentProfile profile = profileOpt.get();
        if (!gateway.providerId().equals(profile.providerId())) {
            return new PaymentAttemptResult(PaymentAttemptOutcome.NOT_CONFIGURED, invoiceId, null,
                    "Payment profile provider '" + profile.providerId()
                            + "' does not match configured gateway '" + gateway.providerId() + "'");
        }
        String key = (idempotencyKey == null || idempotencyKey.isBlank()) ? invoiceId : idempotencyKey;
        ChargeRequest request = new ChargeRequest(key, tenantId, profile.customerRef(),
                profile.paymentMethodRef(), invoice.amountDue(), invoice.currency(),
                "Invoice " + invoiceId, invoiceId);
        ChargeResult result;
        try {
            result = gateway.charge(request);
        } catch (RuntimeException ex) {
            log.warn("Payment gateway threw while charging invoice '{}' for tenant '{}': {}",
                    invoiceId, tenantId, ex.getMessage());
            return new PaymentAttemptResult(PaymentAttemptOutcome.UNKNOWN, invoiceId, null,
                    "Gateway call failed: " + ex.getMessage());
        }
        if (result == null || result.status() == null) {
            return new PaymentAttemptResult(PaymentAttemptOutcome.UNKNOWN, invoiceId, null,
                    "Payment gateway returned no charge status");
        }
        return switch (result.status()) {
            case DECLINED -> new PaymentAttemptResult(PaymentAttemptOutcome.DECLINED, invoiceId,
                    result.providerChargeRef(),
                    result.failureCode() != null ? result.failureCode() : "Gateway declined the charge");
            case PENDING -> new PaymentAttemptResult(PaymentAttemptOutcome.PENDING, invoiceId,
                    result.providerChargeRef(), "Gateway reported the charge as pending");
            case UNKNOWN -> new PaymentAttemptResult(PaymentAttemptOutcome.UNKNOWN, invoiceId,
                    result.providerChargeRef(), "Gateway could not confirm the charge outcome");
            case SUCCEEDED -> settleIfVerified(tenantId, invoice, result);
        };
    }

    private PaymentAttemptResult settleIfVerified(String tenantId, Invoice invoice, ChargeResult result) {
        if (result.providerChargeRef() == null || result.providerChargeRef().isBlank()
                || result.amount() == null || result.currency() == null
                || result.amount().compareTo(invoice.amountDue()) != 0
                || !result.currency().equalsIgnoreCase(invoice.currency())) {
            log.error("Payment gateway reported SUCCEEDED for invoice '{}' (tenant '{}') but the result "
                    + "did not match the invoice amount/currency/reference; refusing to mark it paid. "
                    + "invoice={} {}, result={} {} ref={}", invoice.invoiceId(), tenantId,
                    invoice.amountDue(), invoice.currency(), result.amount(), result.currency(),
                    result.providerChargeRef());
            return new PaymentAttemptResult(PaymentAttemptOutcome.VERIFICATION_FAILED,
                    invoice.invoiceId(), result.providerChargeRef(),
                    "Provider success response did not match the invoice amount, currency or reference");
        }
        Instant paidAt = result.processedAt() != null ? result.processedAt() : Instant.now();
        // The charge reference travels with the settlement: it is what lets the receipt name the
        // provider charge that paid the invoice, and what the invoice-paid event carries.
        billingService.markInvoicePaid(tenantId, invoice.invoiceId(), paidAt, result.providerChargeRef());
        log.info("Invoice '{}' for tenant '{}' settled via provider charge '{}'",
                invoice.invoiceId(), tenantId, result.providerChargeRef());
        return new PaymentAttemptResult(PaymentAttemptOutcome.SETTLED, invoice.invoiceId(),
                result.providerChargeRef(), "Charge succeeded and invoice was marked paid");
    }

    /**
     * Refunds a settled provider charge through the gateway.
     *
     * <p>A refund is a provider operation; this method does not keep a local refund ledger. A
     * gateway error is reported as {@link RefundStatus#UNKNOWN} rather than success.
     *
     * @param tenantId          tenant; must not be null
     * @param providerChargeRef provider charge reference to refund
     * @param amount            amount to refund; must be positive
     * @param currency          currency of the refund
     * @param idempotencyKey    idempotency key for the refund
     * @param reason            optional reason
     * @return refund result; never null
     */
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public RefundResult refund(String tenantId, String providerChargeRef, BigDecimal amount,
            String currency, String idempotencyKey, String reason) {
        requireTenant(tenantId);
        PaymentGateway gateway = requireGateway();
        RefundRequest request = new RefundRequest(idempotencyKey, tenantId, providerChargeRef, amount,
                currency, reason);
        try {
            RefundResult result = gateway.refund(request);
            if (result == null || result.status() == null) {
                return new RefundResult(RefundStatus.UNKNOWN, null, amount, currency, "no_status",
                        "Payment gateway returned no refund status", Instant.now());
            }
            return result;
        } catch (RuntimeException ex) {
            log.warn("Payment gateway threw while refunding charge '{}' for tenant '{}': {}",
                    providerChargeRef, tenantId, ex.getMessage());
            return new RefundResult(RefundStatus.UNKNOWN, null, amount, currency, "gateway_error",
                    "Gateway call failed: " + ex.getMessage(), Instant.now());
        }
    }

    // ── Helpers ────────────────────────────────────────────────────────────────

    private PaymentGateway requireGateway() {
        if (gateway == null) {
            throw new PaymentGatewayException(
                    "No PaymentGateway configured; provide a PaymentGateway bean (the sandbox gateway "
                            + "can be enabled with holon.tenant.billing.payment.sandbox-enabled=true for "
                            + "development only)");
        }
        return gateway;
    }

    private static void requireTenant(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        if (tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId must not be blank");
        }
        TenantContext.requireMatchingTenant(tenantId);
    }

    private <T> T inTransaction(Supplier<T> action) {
        if (transactionTemplate == null) {
            return action.get();
        }
        return transactionTemplate.execute(status -> action.get());
    }
}

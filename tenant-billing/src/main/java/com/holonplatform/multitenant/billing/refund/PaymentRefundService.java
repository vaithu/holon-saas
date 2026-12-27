package com.holonplatform.multitenant.billing.refund;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.billing.Invoice;
import com.holonplatform.multitenant.billing.PaymentReceipt;
import com.holonplatform.multitenant.billing.PaymentRefund;
import com.holonplatform.multitenant.billing.PaymentRefundStatus;
import com.holonplatform.multitenant.billing.TenantBillingException;
import com.holonplatform.multitenant.billing.internal.DatastoreConstraintUtils;
import com.holonplatform.multitenant.billing.internal.InvoiceDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.PaymentReceiptDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.PaymentRefundDatastoreHelper;
import com.holonplatform.multitenant.billing.payment.PaymentCollectionService;
import com.holonplatform.multitenant.billing.payment.RefundResult;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Refunds a settled invoice and keeps the record of what was returned.
 *
 * <h2>Why the platform records refunds</h2>
 * <p>{@link PaymentCollectionService#refund} is a gateway call and nothing else: after it, the
 * invoice still reads {@code PAID} and the receipt still says what was paid. A console that offered
 * it would show a screen that looks exactly as it did before the money moved. This service writes a
 * {@link PaymentRefund} row before the gateway is called and completes it with the gateway's
 * answer, so a refund is visible, countable and bounded.
 *
 * <h2>What it refuses</h2>
 * <ul>
 *   <li>An invoice that is not paid, has no receipt, or was settled outside the platform - there is
 *       no provider charge to refund.</li>
 *   <li>An amount that is not positive, or that is more than what is still refundable. Every
 *       refund that is not {@link PaymentRefundStatus#FAILED} holds its amount against the
 *       balance, so a pending or unknown refund cannot be refunded a second time.</li>
 *   <li>A request without an idempotency key. The key is what turns a retried click into a replay
 *       of the same refund instead of a second one.</li>
 * </ul>
 *
 * <h2>What a refund does not do</h2>
 * <p>It does not un-pay the invoice, does not rewrite the receipt and does not move the tenant back
 * to an earlier plan. A refund returns money; a plan change is a separate decision an operator
 * takes explicitly.
 */
public class PaymentRefundService {

    private static final Logger log = LoggerFactory.getLogger(PaymentRefundService.class);

    private static final int MAX_TEXT_LENGTH = 500;

    private final PaymentRefundDatastoreHelper refundHelper;
    private final InvoiceDatastoreHelper invoiceHelper;
    private final PaymentReceiptDatastoreHelper receiptHelper;
    private final PaymentCollectionService paymentCollection;
    /** Null in a context with no transaction template; the datastore then handles its own. */
    private final TransactionTemplate transactionTemplate;

    public PaymentRefundService(PaymentRefundDatastoreHelper refundHelper, InvoiceDatastoreHelper invoiceHelper,
            PaymentReceiptDatastoreHelper receiptHelper, PaymentCollectionService paymentCollection,
            TransactionTemplate transactionTemplate) {
        this.refundHelper = Objects.requireNonNull(refundHelper, "refundHelper must not be null");
        this.invoiceHelper = Objects.requireNonNull(invoiceHelper, "invoiceHelper must not be null");
        this.receiptHelper = Objects.requireNonNull(receiptHelper, "receiptHelper must not be null");
        this.paymentCollection = Objects.requireNonNull(paymentCollection, "paymentCollection must not be null");
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * Refunds part or all of a settled invoice and records the outcome.
     *
     * <p>Idempotent for an idempotency key that was already used by this tenant: the stored refund
     * comes back and the gateway is not called again, so a retried request cannot refund twice.
     *
     * @param tenantId       tenant; must not be null
     * @param invoiceId      the settled invoice; must not be null
     * @param amount         amount to refund; must be positive and at most what is still refundable
     * @param idempotencyKey key that identifies this request; must not be blank
     * @param reason         why the refund is made, in the operator's words; may be null
     * @return the recorded refund, carrying the gateway's answer; never null
     * @throws TenantBillingException when the invoice cannot be refunded, or the amount is not
     *                                within what is still refundable
     */
    @RequiresPermission({ "BILLING_MANAGE", "ADMIN" })
    public PaymentRefund refund(String tenantId, String invoiceId, BigDecimal amount, String idempotencyKey,
            String reason) {
        requireTenant(tenantId);
        Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        Objects.requireNonNull(amount, "amount must not be null");
        if (amount.signum() <= 0) {
            throw new IllegalArgumentException("A refund amount must be positive, but was " + amount);
        }
        if (amount.scale() > 2) {
            throw new IllegalArgumentException("A refund amount carries at most two decimals, but was " + amount);
        }
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("idempotencyKey must not be blank: a refund without one cannot be "
                    + "retried safely");
        }
        String key = idempotencyKey.trim();

        Optional<PaymentRefund> replay = refundHelper.findByIdempotencyKey(tenantId, key);
        if (replay.isPresent()) {
            log.debug("Refund '{}' was already requested for invoice '{}' under key '{}'", replay.get().refundId(),
                    invoiceId, key);
            return replay.get();
        }

        Invoice invoice = invoiceHelper.findById(invoiceId)
                .orElseThrow(() -> new TenantBillingException(tenantId,
                        "No invoice '" + invoiceId + "' found for tenant '" + tenantId + "'"));
        if (!invoice.tenantId().equals(tenantId)) {
            throw new TenantBillingException(tenantId,
                    "Invoice '" + invoiceId + "' belongs to another tenant; refusing to refund it");
        }
        if (!invoice.isPaid()) {
            throw new TenantBillingException(tenantId,
                    "Invoice '" + invoiceId + "' is " + invoice.status() + ": only a settled invoice can be refunded");
        }
        PaymentReceipt receipt = receiptHelper.findByInvoiceId(tenantId, invoiceId)
                .orElseThrow(() -> new TenantBillingException(tenantId,
                        "No receipt was issued for invoice '" + invoiceId + "', so there is no payment to refund"));
        if (receipt.providerChargeRef() == null || receipt.providerChargeRef().isBlank()) {
            throw new TenantBillingException(tenantId,
                    "Invoice '" + invoiceId + "' was settled without a provider charge (for example by an external "
                            + "billing system or a zero amount): the platform has no charge to refund");
        }
        if (!paymentCollection.isPaymentGatewayConfigured()) {
            throw new TenantBillingException(tenantId,
                    "No payment gateway is configured, so nothing can be refunded");
        }

        BigDecimal refundable = receipt.amount().subtract(reservedAmount(tenantId, invoiceId));
        if (amount.compareTo(refundable) > 0) {
            throw new TenantBillingException(tenantId,
                    "A refund of " + amount + " " + receipt.currency() + " exceeds what is still refundable for "
                            + "invoice '" + invoiceId + "': " + refundable + " " + receipt.currency() + " of "
                            + receipt.amount() + " " + receipt.currency() + " paid");
        }

        int sequence = (int) refundHelper.countByInvoiceId(tenantId, invoiceId) + 1;
        PaymentRefund requested = PaymentRefund.requested(PaymentRefund.refundIdFor(invoiceId, sequence), tenantId,
                invoiceId, sequence, receipt.providerChargeRef(), amount, receipt.currency(), key,
                truncate(reason), Instant.now());
        PaymentRefund stored;
        try {
            stored = inTransaction(() -> refundHelper.insert(requested));
        } catch (RuntimeException ex) {
            if (DatastoreConstraintUtils.isConstraintViolation(ex)) {
                // Another request took the same sequence number or the same idempotency key between
                // the read and the insert. Neither is refunded twice: the caller is told to reload.
                throw new TenantBillingException(tenantId,
                        "Another refund for invoice '" + invoiceId + "' was requested at the same moment; reload the "
                                + "invoice and try again", ex);
            }
            throw ex;
        }

        RefundResult result = paymentCollection.refund(tenantId, receipt.providerChargeRef(), amount,
                receipt.currency(), key, truncate(reason));
        PaymentRefundStatus status = statusOf(result);
        Instant answeredAt = result.processedAt() != null ? result.processedAt() : Instant.now();
        long affected = inTransaction(() -> refundHelper.complete(stored, status, result.providerRefundRef(),
                result.failureCode(), truncate(result.message()), answeredAt));
        if (affected == 0) {
            log.warn("Refund '{}' was already answered by another call; keeping what is stored", stored.refundId());
            return refundHelper.findById(stored.refundId()).orElse(stored);
        }
        PaymentRefund answered = stored.withAnswer(status, result.providerRefundRef(), result.failureCode(),
                truncate(result.message()), answeredAt);
        if (status == PaymentRefundStatus.SUCCEEDED) {
            log.info("Refunded {} {} of invoice '{}' for tenant '{}' (refund '{}', provider refund '{}')", amount,
                    receipt.currency(), invoiceId, tenantId, answered.refundId(), result.providerRefundRef());
        } else {
            log.warn("Refund '{}' of invoice '{}' for tenant '{}' ended as {}: {}", answered.refundId(), invoiceId,
                    tenantId, status, result.message());
        }
        return answered;
    }

    /** Every refund of one invoice of one tenant, in the order they were requested. */
    public List<PaymentRefund> findByInvoiceId(String tenantId, String invoiceId) {
        requireTenant(tenantId);
        Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        return refundHelper.findByInvoiceId(tenantId, invoiceId);
    }

    /** One page of the tenant's refunds, newest request first. */
    public List<PaymentRefund> findByTenant(String tenantId, int offset, int limit) {
        requireTenant(tenantId);
        if (offset < 0) {
            throw new IllegalArgumentException("offset must not be negative");
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be greater than zero");
        }
        return refundHelper.findByTenant(tenantId, offset, limit);
    }

    /** How many refunds the tenant has. */
    public long countByTenant(String tenantId) {
        requireTenant(tenantId);
        return refundHelper.countByTenant(tenantId);
    }

    /** One refund of one tenant, if it exists. */
    public Optional<PaymentRefund> findById(String tenantId, String refundId) {
        requireTenant(tenantId);
        Objects.requireNonNull(refundId, "refundId must not be null");
        return refundHelper.findById(refundId).filter(refund -> refund.tenantId().equals(tenantId));
    }

    /** What has actually been returned for an invoice: the confirmed refunds only. */
    public BigDecimal refundedAmount(String tenantId, String invoiceId) {
        requireTenant(tenantId);
        Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        return refundHelper.findByInvoiceId(tenantId, invoiceId).stream()
                .filter(refund -> refund.status() == PaymentRefundStatus.SUCCEEDED)
                .map(PaymentRefund::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * What is held against an invoice: every refund that is not {@link PaymentRefundStatus#FAILED}.
     * A requested, pending or unknown refund may have moved money, so its amount is not free.
     */
    public BigDecimal reservedAmount(String tenantId, String invoiceId) {
        requireTenant(tenantId);
        Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        return refundHelper.findByInvoiceId(tenantId, invoiceId).stream()
                .filter(refund -> refund.status().reservesAmount())
                .map(PaymentRefund::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * What can still be refunded for an invoice: what the receipt says was paid, minus every
     * refund that still holds its amount.
     *
     * @return the refundable amount, or empty when the invoice has no receipt or was settled
     *         without a provider charge
     */
    public Optional<BigDecimal> refundableAmount(String tenantId, String invoiceId) {
        requireTenant(tenantId);
        Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        return receiptHelper.findByInvoiceId(tenantId, invoiceId)
                .filter(receipt -> receipt.providerChargeRef() != null && !receipt.providerChargeRef().isBlank())
                .map(receipt -> receipt.amount().subtract(reservedAmount(tenantId, invoiceId)));
    }

    private static PaymentRefundStatus statusOf(RefundResult result) {
        if (result == null || result.status() == null) {
            return PaymentRefundStatus.UNKNOWN;
        }
        return switch (result.status()) {
            case SUCCEEDED -> PaymentRefundStatus.SUCCEEDED;
            case FAILED -> PaymentRefundStatus.FAILED;
            case PENDING -> PaymentRefundStatus.PENDING;
            case UNKNOWN -> PaymentRefundStatus.UNKNOWN;
        };
    }

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= MAX_TEXT_LENGTH ? trimmed : trimmed.substring(0, MAX_TEXT_LENGTH);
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

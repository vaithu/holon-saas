package com.holonplatform.multitenant.billing.webhook;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.billing.Invoice;
import com.holonplatform.multitenant.billing.InvoiceStatus;
import com.holonplatform.multitenant.billing.TenantBillingService;
import com.holonplatform.multitenant.billing.WebhookEventLog;
import com.holonplatform.multitenant.billing.WebhookEventStatus;
import com.holonplatform.multitenant.billing.dunning.DunningService;
import com.holonplatform.multitenant.billing.internal.InvoiceDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.WebhookEventLogDatastoreHelper;
import com.holonplatform.multitenant.permissions.SystemPermissionContext;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Handles inbound payment-provider webhooks safely: verify, parse, deduplicate, order-guard,
 * then apply.
 *
 * <h2>Order of operations (do not reorder)</h2>
 * <ol>
 *   <li><b>Verify the signature first</b> on the raw body. Nothing is parsed, bound or persisted
 *       for an unverified request.</li>
 *   <li><b>Parse to the normalised event</b>. Unknown event types are refused, not ignored.</li>
 *   <li><b>Bind the tenant</b> named by the event. The dedup log lives in the tenant schema, so
 *       the tenant must be bound before the transaction begins; the tenant lookup itself runs in
 *       platform scope because the tenant registry is platform data. Unknown tenants are
 *       refused and nothing is written.</li>
 *   <li><b>Insert the dedup row first</b> (primary key {@code provider:eventId}). A replay hits
 *       the unique constraint and is answered {@link WebhookOutcome#DUPLICATE} with no side
 *       effects.</li>
 *   <li><b>Reject stale deliveries</b>: if a newer event for the same resource was already
 *       applied ({@code occurredAt} later than this event's), the row is recorded as
 *       {@link WebhookEventStatus#IGNORED_STALE} and no state is changed.</li>
 *   <li><b>Apply</b>. If application fails, the dedup row is removed (and the transaction rolled
 *       back) so a provider retry can be processed again rather than being stranded as a
 *       duplicate.</li>
 * </ol>
 *
 * <h2>Replay and out-of-order</h2>
 * <p>Replaying the same event id is a no-op. A late-arriving old event cannot revert a newer
 * state because the stale check runs before apply and because the invoice/subscription
 * transitions themselves are monotonic ({@code PAID} cannot revert, {@code EXPIRED} is
 * terminal).
 *
 * <p>A parser is supplied by the application (provider payloads differ). When no parser bean is
 * configured every event is refused with {@link WebhookOutcome#REFUSED_UNKNOWN_EVENT}; there is
 * no default parser that guesses field names.
 */
public class PaymentWebhookService {

    private static final Logger log = LoggerFactory.getLogger(PaymentWebhookService.class);

    private final WebhookSignatureVerifier signatureVerifier;
    /** Null when the application has not supplied a provider parser — events are refused. */
    private final PaymentWebhookEventParser eventParser;
    /** Null when no TenantDetailsLoader exists — events are refused (cannot bind tenant). */
    private final TenantDetailsLoader tenantDetailsLoader;
    private final WebhookEventLogDatastoreHelper eventLogHelper;
    private final InvoiceDatastoreHelper invoiceHelper;
    private final TenantBillingService billingService;
    private final DunningService dunningService;
    private final TransactionTemplate transactionTemplate;

    public PaymentWebhookService(WebhookSignatureVerifier signatureVerifier,
            PaymentWebhookEventParser eventParser, TenantDetailsLoader tenantDetailsLoader,
            WebhookEventLogDatastoreHelper eventLogHelper, InvoiceDatastoreHelper invoiceHelper,
            TenantBillingService billingService, DunningService dunningService,
            TransactionTemplate transactionTemplate) {
        this.signatureVerifier = Objects.requireNonNull(signatureVerifier,
                "signatureVerifier must not be null");
        this.eventParser = eventParser;
        this.tenantDetailsLoader = tenantDetailsLoader;
        this.eventLogHelper = Objects.requireNonNull(eventLogHelper, "eventLogHelper must not be null");
        this.invoiceHelper = Objects.requireNonNull(invoiceHelper, "invoiceHelper must not be null");
        this.billingService = Objects.requireNonNull(billingService, "billingService must not be null");
        this.dunningService = Objects.requireNonNull(dunningService, "dunningService must not be null");
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * Handles one inbound webhook request.
     *
     * <p>Never throws for expected business refusals (bad signature, unknown event, unknown
     * tenant/invoice) — those are returned as a {@link WebhookOutcome}; an unexpected failure is
     * also converted to {@link WebhookOutcome#FAILED} after rolling back so the provider's retry
     * can succeed later.
     *
     * @param request raw request; must not be null
     * @return the outcome; never null
     */
    public WebhookHandleResult handle(PaymentWebhookRequest request) {
        Objects.requireNonNull(request, "request must not be null");

        boolean verified;
        try {
            verified = signatureVerifier.verify(request);
        } catch (RuntimeException ex) {
            log.warn("Webhook signature verification threw for provider '{}'; refusing request: {}",
                    request.providerId(), ex.getMessage());
            verified = false;
        }
        if (!verified) {
            log.warn("Refused webhook from provider '{}': signature verification failed", request.providerId());
            return new WebhookHandleResult(WebhookOutcome.REFUSED_UNVERIFIED, null,
                    "Webhook signature verification failed");
        }

        if (eventParser == null) {
            return new WebhookHandleResult(WebhookOutcome.REFUSED_UNKNOWN_EVENT, null,
                    "No PaymentWebhookEventParser configured; refusing event");
        }
        PaymentWebhookEvent event;
        try {
            event = eventParser.parse(request);
        } catch (UnknownWebhookEventException ex) {
            log.warn("Refused unknown webhook event from provider '{}': {}", request.providerId(), ex.getMessage());
            return new WebhookHandleResult(WebhookOutcome.REFUSED_UNKNOWN_EVENT, null, ex.getMessage());
        } catch (RuntimeException ex) {
            log.warn("Malformed webhook payload from provider '{}': {}", request.providerId(), ex.getMessage());
            return new WebhookHandleResult(WebhookOutcome.FAILED, null,
                    "Could not parse webhook payload: " + ex.getMessage());
        }
        if (event == null) {
            return new WebhookHandleResult(WebhookOutcome.FAILED, null, "Parser returned no event");
        }
        if (!request.providerId().equals(event.providerId())) {
            return new WebhookHandleResult(WebhookOutcome.REFUSED_UNKNOWN_EVENT, event.eventId(),
                    "Parsed event provider does not match request provider");
        }
        if (tenantDetailsLoader == null) {
            return new WebhookHandleResult(WebhookOutcome.FAILED, event.eventId(),
                    "No TenantDetailsLoader configured; cannot bind tenant for webhook event");
        }

        TenantDetails tenant;
        try {
            // The tenant registry is platform data, so the lookup runs in platform scope; the
            // returned details are then bound for the tenant-schema transaction below.
            tenant = TenantContext.callInPlatformScope(() -> tenantDetailsLoader.load(event.tenantId()));
        } catch (RuntimeException ex) {
            log.warn("Refused webhook event '{}': unknown tenant '{}'", event.eventId(), event.tenantId());
            return new WebhookHandleResult(WebhookOutcome.REFUSED_UNKNOWN_RESOURCE, event.eventId(),
                    "Unknown tenant '" + event.tenantId() + "'");
        }
        if (tenant == null) {
            return new WebhookHandleResult(WebhookOutcome.REFUSED_UNKNOWN_RESOURCE, event.eventId(),
                    "Unknown tenant '" + event.tenantId() + "'");
        }

        try {
            // Bind the tenant BEFORE the transaction begins: the transaction acquires its
            // connection from the tenant-aware DataSource at begin time, so binding afterwards
            // would run against the wrong schema.
            //
            // The caller was authenticated by the provider's signature, not by a tenant user, so
            // the billing/dunning writes below (markInvoicePaid, onPaymentSucceeded,
            // onPaymentFailed, cancel) run in an explicit system permission scope — those
            // methods are @RequiresPermission-guarded and there is no principal here. The scope
            // covers only this one verified event and exits with it, so nothing outside the
            // webhook path inherits the bypass.
            return TenantContextTemplate.call(tenant, () -> SystemPermissionContext.callAsSystem(
                    () -> inTransaction(() -> processEvent(event, request))));
        } catch (RuntimeException ex) {
            log.error("Failed to apply webhook event '{}' for tenant '{}': {}",
                    event.eventId(), event.tenantId(), ex.getMessage(), ex);
            return new WebhookHandleResult(WebhookOutcome.FAILED, event.eventId(),
                    "Failed to apply event: " + ex.getMessage());
        }
    }

    private WebhookHandleResult processEvent(PaymentWebhookEvent event, PaymentWebhookRequest request) {
        Instant now = Instant.now();
        String eventLogId = request.providerId() + ":" + event.eventId();
        WebhookEventLog logRow = new WebhookEventLog(eventLogId, request.providerId(), event.eventId(),
                event.type(), event.tenantId(), event.resourceId(), event.occurredAt(), now,
                WebhookEventStatus.PROCESSED, now);
        if (!eventLogHelper.insertIfAbsent(logRow)) {
            log.debug("Webhook event '{}' for tenant '{}' was already processed", event.eventId(),
                    event.tenantId());
            return new WebhookHandleResult(WebhookOutcome.DUPLICATE, event.eventId(),
                    "Event was already processed");
        }

        if (event.resourceId() != null && !event.resourceId().isBlank()) {
            Instant latest = eventLogHelper.findLatestProcessedOccurredAt(event.tenantId(),
                    event.resourceId(), eventLogId);
            if (latest != null && event.occurredAt().isBefore(latest)) {
                eventLogHelper.markStatus(eventLogId, WebhookEventStatus.IGNORED_STALE, now);
                log.info("Ignored stale webhook event '{}' for tenant '{}' (occurredAt {} < already applied {})",
                        event.eventId(), event.tenantId(), event.occurredAt(), latest);
                return new WebhookHandleResult(WebhookOutcome.IGNORED_STALE, event.eventId(),
                        "Event is older than an already-applied event for resource " + event.resourceId());
            }
        }

        WebhookHandleResult refusal;
        try {
            refusal = apply(event);
        } catch (RuntimeException ex) {
            // Remove the dedup row so a provider retry is processed again instead of being
            // mistaken for a duplicate; the surrounding transaction rolls back any partial state.
            eventLogHelper.deleteById(eventLogId);
            throw ex;
        }
        if (refusal != null) {
            eventLogHelper.deleteById(eventLogId);
            return refusal;
        }
        eventLogHelper.markStatus(eventLogId, WebhookEventStatus.PROCESSED, now);
        return new WebhookHandleResult(WebhookOutcome.PROCESSED, event.eventId(), "Processed");
    }

    /**
     * Applies the event's side effects. Returns {@code null} when applied, or a refusal result
     * when the referenced resource is unknown (in which case the caller removes the dedup row).
     */
    private WebhookHandleResult apply(PaymentWebhookEvent event) {
        switch (event.type()) {
            case INVOICE_PAID -> {
                WebhookHandleResult refusal = requireLocalInvoice(event);
                if (refusal != null) {
                    return refusal;
                }
                billingService.markInvoicePaid(event.tenantId(), event.resourceId(), event.occurredAt());
                dunningService.onPaymentSucceeded(event.tenantId(), event.resourceId(), event.occurredAt());
                log.info("Applied INVOICE_PAID for invoice '{}' (tenant '{}')", event.resourceId(),
                        event.tenantId());
                return null;
            }
            case INVOICE_PAYMENT_FAILED -> {
                WebhookHandleResult refusal = requireLocalInvoice(event);
                if (refusal != null) {
                    return refusal;
                }
                Optional<Invoice> invoice = invoiceHelper.findById(event.resourceId());
                if (invoice.isPresent() && invoice.get().status() == InvoiceStatus.PAID) {
                    // Monotonic: a failure notification, however ordered, can never reopen a
                    // settled invoice; accept and record the event without changing anything.
                    log.info("Ignoring payment failure for already-paid invoice '{}' (tenant '{}')",
                            event.resourceId(), event.tenantId());
                    return null;
                }
                invoiceHelper.markPastDue(event.resourceId());
                dunningService.onPaymentFailed(event.tenantId(), event.resourceId(), event.occurredAt());
                log.info("Applied INVOICE_PAYMENT_FAILED for invoice '{}' (tenant '{}')",
                        event.resourceId(), event.tenantId());
                return null;
            }
            case SUBSCRIPTION_CANCELLED -> {
                billingService.cancel(event.tenantId());
                log.info("Applied SUBSCRIPTION_CANCELLED for tenant '{}'", event.tenantId());
                return null;
            }
            default -> {
                return new WebhookHandleResult(WebhookOutcome.REFUSED_UNKNOWN_EVENT, event.eventId(),
                        "Unsupported event type " + event.type());
            }
        }
    }

    /**
     * Verifies the event references an invoice that exists and belongs to the event's tenant.
     * Returns {@code null} when valid, otherwise the refusal result.
     */
    private WebhookHandleResult requireLocalInvoice(PaymentWebhookEvent event) {
        String invoiceId = event.resourceId();
        if (invoiceId == null || invoiceId.isBlank()) {
            return new WebhookHandleResult(WebhookOutcome.REFUSED_UNKNOWN_RESOURCE, event.eventId(),
                    event.type() + " event carries no invoice resource id");
        }
        Optional<Invoice> invoice = invoiceHelper.findById(invoiceId);
        if (invoice.isEmpty()) {
            return new WebhookHandleResult(WebhookOutcome.REFUSED_UNKNOWN_RESOURCE, event.eventId(),
                    "Unknown invoice '" + invoiceId + "'");
        }
        if (!invoice.get().tenantId().equals(event.tenantId())) {
            return new WebhookHandleResult(WebhookOutcome.REFUSED_UNKNOWN_RESOURCE, event.eventId(),
                    "Invoice '" + invoiceId + "' does not belong to tenant '" + event.tenantId() + "'");
        }
        return null;
    }

    private <T> T inTransaction(Supplier<T> action) {
        if (transactionTemplate == null) {
            return action.get();
        }
        return transactionTemplate.execute(status -> action.get());
    }
}

package com.holonplatform.multitenant.demo.mail;

import com.holonplatform.mail.MailAddress;
import com.holonplatform.mail.OutgoingMessage;
import com.holonplatform.mail.classify.MailClassifier;
import com.holonplatform.mail.classify.StandardCategories;
import com.holonplatform.mail.processor.MailMessageHandler;
import com.holonplatform.mail.processor.MailProcessingContext;
import com.holonplatform.mail.processor.MailProcessingResult;
import com.holonplatform.mail.processor.MailProcessor;
import com.holonplatform.mail.processor.MailRoute;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.demo.service.DemoLedger;
import com.holonplatform.multitenant.mail.TenantMailAccount;
import com.holonplatform.multitenant.mail.TenantMailProcessorCustomizer;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * F28 — what the automation recognises, and what it does about each thing.
 *
 * <h2>The shape of the contract</h2>
 * <p>A {@link TenantMailProcessorCustomizer} is handed a half-built {@link MailProcessor.Builder}
 * for one tenant and may configure it freely. Everything a workspace's automation consists of —
 * how messages are recognised, which handler each kind goes to, what gets labelled, whether
 * messages are marked read — is decided here. The framework contributes the machinery; this class
 * contributes the policy.
 *
 * <p>Because it runs per tenant, the policy can differ per tenant: read a setting off
 * {@link TenantDetails}, or check {@code tenant.hasFeature(..)}, and a workspace on a cheaper plan
 * gets labelling but no auto-reply. The demo keeps one policy for all workspaces so that the
 * interesting variable on screen is the <em>message</em>, not the configuration.
 *
 * <h2>Why handlers return a result instead of acting</h2>
 * <p>A handler never touches the mailbox. It returns a {@link MailProcessingResult} describing
 * what should happen — reply with this, add that label, record this reference — and the processor
 * applies it. Three things follow, and they are the reason the design is worth pointing at:
 * <ul>
 *   <li>Handlers are plain functions, unit-testable without a mailbox.</li>
 *   <li>When a handler throws, <em>nothing</em> is applied. There is no half-processed message
 *       wearing a "done" label it did not earn.</li>
 *   <li>The side effects happen in one place, in a fixed order: reply first, then labels, then
 *       mark as read. If the send fails the message keeps its original labels and is retried;
 *       doing it the other way round would eventually leave a message labelled "answered" that
 *       nobody ever answered.</li>
 * </ul>
 */
@Component
public class DemoMailAutomation implements TenantMailProcessorCustomizer {

    /** Workflow labels the automation applies, shown in the inbox grid. */
    public static final String LABEL_QUOTED = "Quoted";
    public static final String LABEL_BOOKED = "Booked";
    public static final String LABEL_PAYMENT_CHASED = "Payment/Chased";
    public static final String LABEL_PROCESSED = "Automated";

    private final DemoLedger ledger;

    private final AtomicInteger quoteSequence = new AtomicInteger();

    public DemoMailAutomation(DemoLedger ledger) {
        this.ledger = Objects.requireNonNull(ledger, "ledger must not be null");
    }

    @Override
    public void customize(TenantDetails tenant, TenantMailAccount account,
            MailProcessor.Builder builder) {

        final String tenantId = tenant.tenantId();

        builder.classifier(classifier())
                .route(quotationRoute(tenantId))
                .route(invoiceRoute(tenantId))
                .route(paymentRequestRoute(tenantId))
                // Stamps every message with "Auto/<CATEGORY>", so the owner can see what the
                // classifier concluded directly in the mail client, without opening this app.
                .labelWithCategory(true)
                .categoryLabelPrefix("Auto/")
                // Applied to anything the pipeline finished with, which is what makes an
                // unprocessed backlog visible at a glance.
                .processedLabel(LABEL_PROCESSED)
                .errorLabel("Automation/Failed")
                .markAsRead(true);
    }

    // ── Recognition ───────────────────────────────────────────────────────────

    /**
     * Keyword rules over the subject and the first part of the body.
     *
     * <p>Deliberately not machine learning. The rule classifier is a {@link MailClassifier}
     * implementation like any other, so an application that wants an LLM or a trained model
     * replaces this one method and changes nothing else — which is the point of the SPI. Rules
     * are what a demo can show working, offline, in a second.
     *
     * <p>{@code extract} pulls structured fields out of the text while matching, so a handler can
     * ask for the quantity or the invoice number without re-parsing the body itself.
     */
    private static MailClassifier classifier() {
        return MailClassifier.rules()
                .category(StandardCategories.QUOTATION_REQUEST, rule -> rule
                        .subjectTerms("quote", "quotation", "rfq", "pricing", "price list")
                        .bodyTerms("please quote", "send us a quote", "how much", "best price")
                        .extract("quantity", "(?i)(\\d+)\\s*(?:units|pieces|pcs|nos)")
                        .extract("product", "(?i)(?:for|of)\\s+([A-Za-z][A-Za-z0-9 \\-]{2,40})")
                        .minConfidence(0.3))
                .category(StandardCategories.INVOICE, rule -> rule
                        .subjectTerms("invoice", "bill", "tax invoice")
                        .bodyTerms("invoice number", "amount due", "please find attached")
                        .attachmentTerms("invoice", ".pdf")
                        .extract("invoiceNumber", "(?i)invoice\\s*(?:no\\.?|number|#)?\\s*([A-Z0-9\\-]{3,20})")
                        .minConfidence(0.3))
                .category(StandardCategories.PAYMENT_REQUEST, rule -> rule
                        .subjectTerms("payment", "overdue", "reminder", "outstanding", "dues")
                        .bodyTerms("payment is overdue", "kindly remit", "settle the outstanding")
                        .extract("amount", "(?i)(?:rs\\.?|inr|usd|\\$)\\s*([0-9,]+(?:\\.[0-9]{2})?)")
                        .minConfidence(0.3))
                .build();
    }

    // ── Routing and handling ──────────────────────────────────────────────────

    /**
     * The original brief, end to end: recognise a request for a quotation, price it, answer it,
     * and leave a record behind.
     */
    private MailRoute quotationRoute(String tenantId) {
        return MailRoute.builder("quotation")
                .whenCategory(StandardCategories.QUOTATION_REQUEST)
                .order(10)
                .handledBy(context -> {
                    final String quoteNumber = "Q-" + String.format("%04d",
                            quoteSequence.incrementAndGet());
                    final int quantity = context.field("quantity")
                            .map(DemoMailAutomation::parseIntOrZero).orElse(10);
                    final String product = context.field("product").orElse("the requested items");
                    final long total = quantity * 2500L;

                    ledger.append(tenantId, "Quotation " + quoteNumber + " prepared for "
                            + senderOf(context) + " — " + quantity + " x " + product
                            + " = " + total);

                    return MailProcessingResult.handled()
                            .reply(quotationReply(context, quoteNumber, quantity, product, total))
                            .addLabel(LABEL_QUOTED)
                            .reference(quoteNumber)
                            .detail("Quoted " + quantity + " x " + product + " at " + total)
                            .build();
                });
    }

    /**
     * An inbound supplier invoice: booked, labelled, and deliberately <em>not</em> answered.
     *
     * <p>Replying to every invoice would be noise, so the action here is to record it and let the
     * owner see it in the activity log. That is the "default action, and tell the owner what it
     * was" half of the brief: silence towards the sender, but never silence towards the owner.
     */
    private MailRoute invoiceRoute(String tenantId) {
        return MailRoute.builder("invoice")
                .whenCategory(StandardCategories.INVOICE)
                .order(20)
                .handledBy(context -> {
                    final String invoiceNumber = context.field("invoiceNumber").orElse("unnumbered");

                    ledger.append(tenantId, "Supplier invoice " + invoiceNumber + " booked from "
                            + senderOf(context));

                    return MailProcessingResult.handled()
                            .addLabel(LABEL_BOOKED)
                            .reference(invoiceNumber)
                            .detail("Booked for review; no reply sent")
                            .build();
                });
    }

    /** A payment chase: acknowledged immediately, so the sender knows it landed. */
    private MailRoute paymentRequestRoute(String tenantId) {
        return MailRoute.builder("payment-request")
                .whenCategory(StandardCategories.PAYMENT_REQUEST)
                .order(30)
                .handledBy(context -> {
                    final String amount = context.field("amount").orElse("the outstanding amount");

                    ledger.append(tenantId, "Payment chase acknowledged from " + senderOf(context)
                            + " for " + amount);

                    return MailProcessingResult.handled()
                            .reply(acknowledgementReply(context, amount))
                            .addLabel(LABEL_PAYMENT_CHASED)
                            .detail("Acknowledged " + amount + "; routed to accounts payable")
                            .build();
                });
    }

    // ── Replies ───────────────────────────────────────────────────────────────

    /**
     * Builds the quotation reply.
     *
     * <p>Only the body is set. Recipient, subject, {@code In-Reply-To} and {@code References} are
     * filled in by the provider from the message being answered, so the reply threads correctly in
     * the sender's client and a handler cannot accidentally send a "reply" to the wrong person.
     */
    private static OutgoingMessage quotationReply(MailProcessingContext context, String quoteNumber,
            int quantity, String product, long total) {

        return OutgoingMessage.builder()
                .textBody("""
                        Thank you for your enquiry.

                        Quotation %s
                        ------------------------
                        Item      : %s
                        Quantity  : %d
                        Unit price: 2,500
                        Total     : %,d

                        This quotation is valid for 30 days. Reply to this message to confirm
                        and we will raise the order.

                        Regards,
                        Sales automation
                        """.formatted(quoteNumber, product, quantity, total))
                .build();
    }

    private static OutgoingMessage acknowledgementReply(MailProcessingContext context,
            String amount) {

        return OutgoingMessage.builder()
                .textBody("""
                        Thank you for the reminder regarding %s.

                        It has been logged and passed to our accounts payable team, who will
                        confirm the payment date shortly.

                        Regards,
                        Accounts automation
                        """.formatted(amount))
                .build();
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static String senderOf(MailProcessingContext context) {
        final MailAddress from = context.message().from();
        return from == null ? "an unknown sender" : from.address();
    }

    private static int parseIntOrZero(String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            // The regex captured digits, so this is close to unreachable; falling back to the
            // route's default beats failing a message over a parse.
            return 0;
        }
    }

    /**
     * The handler used when nothing matched, replacing the framework's record-only default.
     *
     * <p>Registered as a bean named {@code mailDefaultHandler} would apply to a single-tenant
     * pipeline; here it is reachable for tests and documents what "no route matched" means — the
     * message is still recorded, still labelled, and still visible to the owner. Nothing is
     * silently dropped.
     */
    public static MailMessageHandler unrecognisedHandler() {
        return context -> MailProcessingResult.handled()
                .addLabel("Needs review")
                .detail("Not recognised; left for a human")
                .build();
    }
}

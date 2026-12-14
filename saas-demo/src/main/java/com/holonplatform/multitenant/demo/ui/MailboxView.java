package com.holonplatform.multitenant.demo.ui;

import com.holonplatform.mail.MailMessage;
import com.holonplatform.mail.processor.MailProcessingReport;
import com.holonplatform.mail.store.ProcessedMessageRecord;
import com.holonplatform.mail.store.ProcessedMessageStore;
import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.demo.mail.DemoMailSamples;
import com.holonplatform.multitenant.demo.mail.DemoMailbox;
import com.holonplatform.multitenant.demo.mail.DemoMailboxRegistry;
import com.holonplatform.multitenant.demo.service.DemoRoles;
import com.holonplatform.multitenant.mail.TenantMailService;
import com.holonplatform.multitenant.permissions.TenantPermissionService;
import com.holonplatform.multitenant.permissions.view.annotation.SecuredView;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.details.Details;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.notification.NotificationVariant;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;

import jakarta.annotation.security.PermitAll;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;

/**
 * F28 — mail automation: read the inbox, work out what each message is, act on it, and leave the
 * owner a record of what was done and when.
 *
 * <h2>What this screen is for</h2>
 * <p>Everything here happens against this workspace's own mailbox and writes to this workspace's
 * own schema. Sign in as another workspace and the inbox, the replies and the activity log are
 * all empty — not filtered, genuinely separate — which is the claim the multi-tenant mail bridge
 * exists to make good on.
 *
 * <p>The three buttons at the top deliver a sample message each. Nothing is processed on
 * delivery: the automation runs on a schedule, and "Run the automation now" triggers the same
 * code path the scheduler uses, so what is seen on screen is what happens unattended at 3am.
 */
@Route(value = "mailbox", layout = MainLayout.class)
@PageTitle("Mail automation")
@SecuredView(id = "mailbox", displayName = "Mail automation", category = "Automation",
        actions = {"READ", "PROCESS"})
@PermitAll
public class MailboxView extends PermissionGuardedView {

    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

    private final DemoMailboxRegistry mailboxes;
    private final TenantMailService mailService;
    private final ProcessedMessageStore activityStore;

    private final Grid<MailMessage> inbox = new Grid<>(MailMessage.class, false);
    private final Grid<ProcessedMessageRecord> activity =
            new Grid<>(ProcessedMessageRecord.class, false);
    private final Grid<DemoMailbox.SentReply> replies =
            new Grid<>(DemoMailbox.SentReply.class, false);

    public MailboxView(TenantPermissionService permissionService, DemoMailboxRegistry mailboxes,
            TenantMailService mailService, ProcessedMessageStore activityStore) {

        super(permissionService, DemoRoles.MAILBOX_VIEW);
        this.mailboxes = mailboxes;
        this.mailService = mailService;
        this.activityStore = activityStore;

        add(new H2("Mail automation"),
                new Paragraph("The mailbox for this workspace is " + accountId()
                        + ". Deliver a message, then run the automation and watch what it decides."),
                deliveryBar(),
                inboxSection(),
                activitySection(),
                repliesSection(),
                explainer());

        refresh();
    }

    // ── Controls ──────────────────────────────────────────────────────────────

    private HorizontalLayout deliveryBar() {
        Button quotation = new Button("Deliver a quotation request",
                event -> deliver(DemoMailSamples.quotationRequest(), "Quotation request delivered"));
        Button invoice = new Button("Deliver an invoice",
                event -> deliver(DemoMailSamples.supplierInvoice(), "Supplier invoice delivered"));
        Button payment = new Button("Deliver a payment reminder",
                event -> deliver(DemoMailSamples.paymentReminder(), "Payment reminder delivered"));
        Button unknown = new Button("Deliver something unrecognisable",
                event -> deliver(DemoMailSamples.unrecognised(), "Unrecognisable message delivered"));

        Button run = new Button("Run the automation now", event -> runNow());
        run.addThemeVariants(ButtonVariant.LUMO_PRIMARY);

        Button reset = new Button("Empty the mailbox", event -> {
            mailbox().clear();
            Notification.show("Mailbox emptied. The activity log is kept — it is the audit trail.");
            refresh();
        });
        reset.addThemeVariants(ButtonVariant.LUMO_TERTIARY);

        HorizontalLayout bar = new HorizontalLayout(quotation, invoice, payment, unknown, run, reset);
        bar.setWrap(true);
        return bar;
    }

    private void deliver(MailMessage.Builder sample, String message) {
        mailbox().deliver(sample);
        Notification.show(message + " — it is unread and unprocessed until the automation runs.");
        refresh();
    }

    /**
     * Runs the pipeline for this workspace only.
     *
     * <p>Calling the service rather than the processor matters: the service binds the tenant
     * context, takes the cross-node lease so two servers cannot process the same mailbox at once,
     * resolves this workspace's account, and restores whatever context the request arrived with.
     * A button that reached past it into the processor would quietly write into the platform
     * schema instead of this workspace's.
     */
    private void runNow() {
        final Optional<MailProcessingReport> report = mailService.poll(tenant());

        if (report.isEmpty()) {
            Notification.show("Nothing ran — either this workspace has no mail account, or "
                            + "another node currently holds the lease.")
                    .addThemeVariants(NotificationVariant.LUMO_CONTRAST);
            return;
        }

        final MailProcessingReport result = report.get();
        Notification.show("Fetched %d, handled %d, skipped %d, failed %d in %d ms."
                        .formatted(result.fetched(), result.handled(), result.skipped(),
                                result.failed(), result.duration().toMillis()))
                .addThemeVariants(result.hasFailures()
                        ? NotificationVariant.LUMO_ERROR
                        : NotificationVariant.LUMO_SUCCESS);
        refresh();
    }

    // ── Sections ──────────────────────────────────────────────────────────────

    private Details inboxSection() {
        inbox.addColumn(MailMessage::subjectOrEmpty).setHeader("Subject").setFlexGrow(2);
        inbox.addColumn(message -> message.from() == null ? "-" : message.from().address())
                .setHeader("From").setFlexGrow(1);
        inbox.addColumn(message -> String.join(", ", message.labelNames()))
                .setHeader("Labels").setFlexGrow(2);
        inbox.addColumn(message -> message.unread() ? "unread" : "read").setHeader("State");
        inbox.setAllRowsVisible(true);

        return section("The mailbox", inbox);
    }

    /**
     * The owner-facing record — the answer to "what did it do, and when?".
     *
     * <p>This is the only part of the feature that is persisted, and it is deliberately written
     * for every message the pipeline touched, including the ones it did not recognise and the
     * ones that failed. An automation that only records its successes is not an audit trail.
     *
     * <p>It is also what makes the pipeline idempotent: before processing, the store is asked
     * whether this {@code (account, message)} pair has been seen. Run the automation twice and
     * the second run skips everything rather than sending every reply again.
     */
    private Details activitySection() {
        activity.addColumn(record -> TIME.format(record.processedAt())).setHeader("When");
        activity.addColumn(record -> record.category() == null ? "-" : record.category().id())
                .setHeader("Recognised as");
        activity.addColumn(record -> "%.2f".formatted(record.confidence())).setHeader("Confidence");
        activity.addColumn(ProcessedMessageRecord::subject).setHeader("Subject").setFlexGrow(2);
        activity.addColumn(record -> record.status().name()).setHeader("Outcome");
        activity.addColumn(record -> record.findAction().orElse("-"))
                .setHeader("Action taken").setFlexGrow(2);
        activity.addColumn(record -> record.findReference().orElse("-")).setHeader("Reference");
        activity.setAllRowsVisible(true);

        return section("What the automation did, and when", activity);
    }

    private Details repliesSection() {
        replies.addColumn(reply -> TIME.format(reply.sentAt())).setHeader("Sent");
        replies.addColumn(DemoMailbox.SentReply::recipients).setHeader("To");
        replies.addColumn(DemoMailbox.SentReply::subject).setHeader("Subject").setFlexGrow(2);
        replies.addColumn(DemoMailbox.SentReply::body).setHeader("Body").setFlexGrow(3);
        replies.setAllRowsVisible(true);

        return section("Replies the automation sent", replies);
    }

    /** The marketing copy: what each moving part is, and why it is a separate part. */
    private static Details explainer() {
        Details details = new Details();
        details.setSummary(new H3("How this works"));
        details.add(
                bullet("Provider-agnostic.", "The pipeline talks to a MailProvider interface, not "
                        + "to Gmail. This demo plugs in an in-memory mailbox so it runs offline; "
                        + "an application swaps in the Gmail module by adding a dependency and a "
                        + "credentials file, and changes no automation code."),
                bullet("Classification is pluggable.", "A MailClassifier decides what a message "
                        + "is, from its subject, body, sender and attachments. The demo uses "
                        + "keyword rules because they are inspectable; swapping in a model is one "
                        + "bean, and the handlers below do not change."),
                bullet("Handlers describe, the processor acts.", "A handler returns a result — "
                        + "reply with this, add that label — and never touches the mailbox itself. "
                        + "So handlers are testable without a mailbox, and a handler that throws "
                        + "leaves no half-finished state behind."),
                bullet("Side effects happen in a safe order.", "Reply first, then label, then mark "
                        + "as read. If sending fails the message keeps its original labels and is "
                        + "retried, instead of sitting there labelled 'answered' with no answer."),
                bullet("Processed exactly once.", "Idempotency is keyed on (account, message). "
                        + "Run the automation twice and the second pass skips everything — no "
                        + "duplicate quotations, no duplicate ledger rows."),
                bullet("Per workspace, end to end.", "Each workspace gets its own mail account, "
                        + "its own pipeline configuration and its own activity table inside its "
                        + "own schema. One workspace's automation failing does not stop the "
                        + "others' from running."),
                bullet("Safe across servers.", "Before polling a workspace, a node takes a short "
                        + "lease on that mailbox. A second node finds the lease held and moves on, "
                        + "so scaling out does not mean sending every quotation twice."),
                bullet("Nothing is silently dropped.", "A message nobody recognised is still "
                        + "recorded, still labelled and still shown above. The owner is always "
                        + "told what arrived and what was decided about it."));
        return details;
    }

    private static Details section(String title, com.vaadin.flow.component.Component content) {
        Details details = new Details();
        details.setSummary(new H3(title));
        details.add(content);
        details.setOpened(true);
        return details;
    }

    private static Paragraph bullet(String title, String body) {        Paragraph paragraph = new Paragraph();
        paragraph.getElement().setProperty("innerHTML",
                "<strong>" + title + "</strong> " + body);
        return paragraph;
    }

    // ── State ─────────────────────────────────────────────────────────────────

    private void refresh() {
        inbox.setItems(mailbox().messages());
        replies.setItems(mailbox().sentReplies());
        activity.setItems(recentActivity());
    }

    private List<ProcessedMessageRecord> recentActivity() {
        return activityStore.findRecent(
                ProcessedMessageStore.ActivityQuery.ofAccount(accountId(), 50));
    }

    private DemoMailbox mailbox() {
        return mailboxes.mailboxOf(tenantId());
    }

    private static String accountId() {
        return DemoMailboxRegistry.addressFor(tenantId());
    }

    private static TenantDetails tenant() {
        return TenantContext.get()
                .orElseThrow(() -> new IllegalStateException("No tenant bound to the current request"));
    }

    private static String tenantId() {
        return tenant().tenantId();
    }
}

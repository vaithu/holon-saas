package com.holonplatform.multitenant.demo.mail;

import com.holonplatform.mail.MailLabel;
import com.holonplatform.mail.MailMessage;
import com.holonplatform.mail.MailQuery;
import com.holonplatform.mail.OutgoingMessage;
import com.holonplatform.mail.provider.MailProvider;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An in-memory {@link MailProvider}: one tenant's mailbox, with no network and no credentials.
 *
 * <h2>Why the demo does not talk to Gmail</h2>
 * <p>A demo has to run on a laptop with no Google Workspace, no service account key and no
 * domain-wide delegation grant. Swapping the provider is the supported way to do that —
 * {@code MailProvider} is the framework's single integration seam, so everything above it
 * (classification, routing, labelling, replying, the activity log, per-tenant isolation and the
 * cross-node lease) runs here exactly as it does against a real mailbox. Only the last inch
 * changes.
 *
 * <p>That is also the honest claim to make about the framework: if this class can stand in for
 * Gmail without the pipeline noticing, the abstraction holds.
 *
 * <h2>Fidelity</h2>
 * <p>The behaviours the pipeline actually depends on are reproduced rather than stubbed:
 * <ul>
 *   <li>Labels are addressed by <em>name</em> by the processor and resolved to ids by the
 *       provider, so this class keeps a real name&rarr;id registry and {@link #ensureLabel}
 *       creates on demand, as Gmail's {@code labels.create} does.</li>
 *   <li>{@link #updateLabels} takes label <em>ids</em>, not names — the same asymmetry the Gmail
 *       API has, and the place where a careless fake would quietly diverge.</li>
 *   <li>Messages are immutable records, so a label change or a read receipt replaces the stored
 *       instance; a handler holding an older reference sees the state it was given, as it would
 *       with a remote mailbox.</li>
 * </ul>
 *
 * <p>Every method is synchronized on the instance. The scheduled poller, the UI thread that
 * injects a sample message and the UI thread that renders the inbox all touch the same mailbox
 * concurrently.
 */
public final class DemoMailbox implements MailProvider {

    /** Label every mailbox starts with, matching the query the pipeline polls by default. */
    public static final String INBOX = "INBOX";

    private final String accountId;

    private final Map<String, MailMessage> messages = new LinkedHashMap<>();
    private final Map<String, MailLabel> labelsByName = new LinkedHashMap<>();
    private final List<SentReply> sentReplies = new ArrayList<>();

    private final AtomicInteger messageSequence = new AtomicInteger();
    private final AtomicInteger replySequence = new AtomicInteger();

    public DemoMailbox(String accountId) {
        this.accountId = accountId;
        ensureLabel(INBOX);
    }

    // ── MailProvider ──────────────────────────────────────────────────────────

    @Override
    public String getAccountId() {
        return accountId;
    }

    /**
     * Applies the parts of the query the pipeline actually sets: label inclusion and exclusion,
     * unread-only, the arrival cut-off and the page size.
     *
     * <p>{@code rawQuery} is ignored on purpose. It is Gmail search syntax, and interpreting it
     * here would mean writing a search engine to make a fake look clever. The demo drives routing
     * through labels and the classifier instead, which is what a provider-portable application
     * would do anyway.
     */
    @Override
    public synchronized List<MailMessage> fetch(MailQuery query) {
        final List<MailMessage> matches = new ArrayList<>();
        for (MailMessage message : messages.values()) {
            if (matches.size() >= query.maxResults()) {
                break;
            }
            if (query.unreadOnly() && !message.unread()) {
                continue;
            }
            if (!query.includeLabels().isEmpty()
                    && query.includeLabels().stream().noneMatch(label -> hasLabel(message, label))) {
                continue;
            }
            if (query.excludeLabels().stream().anyMatch(label -> hasLabel(message, label))) {
                continue;
            }
            if (query.after() != null && message.sentAt() != null
                    && message.sentAt().isBefore(query.after())) {
                continue;
            }
            matches.add(message);
        }
        return List.copyOf(matches);
    }

    @Override
    public synchronized Optional<MailMessage> findByHandle(String messageId) {
        return Optional.ofNullable(messages.get(messageId));
    }

    @Override
    public synchronized byte[] getAttachmentContent(String messageId, String attachmentId) {
        return findByHandle(messageId).stream()
                .flatMap(message -> message.attachments().stream())
                .filter(attachment -> attachment.id().equals(attachmentId))
                .findFirst()
                .map(attachment -> attachment.content())
                .orElse(new byte[0]);
    }

    @Override
    public synchronized List<MailLabel> getLabels() {
        return List.copyOf(labelsByName.values());
    }

    @Override
    public synchronized MailLabel ensureLabel(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("label name must not be blank");
        }
        final String trimmed = name.trim();
        return labelsByName.computeIfAbsent(normalize(trimmed),
                key -> MailLabel.of("lbl_" + key.replace('/', '_'), trimmed));
    }

    @Override
    public synchronized void updateLabels(String messageId, Collection<String> addLabelIds,
            Collection<String> removeLabelIds) {

        final MailMessage message = messages.get(messageId);
        if (message == null) {
            return;
        }
        final Set<String> labelIds = new LinkedHashSet<>(message.labelIds());
        final Set<String> labelNames = new LinkedHashSet<>(message.labelNames());

        if (removeLabelIds != null) {
            for (String id : removeLabelIds) {
                labelIds.remove(id);
                nameOf(id).ifPresent(labelNames::remove);
            }
        }
        if (addLabelIds != null) {
            for (String id : addLabelIds) {
                labelIds.add(id);
                nameOf(id).ifPresent(labelNames::add);
            }
        }
        store(replaceLabels(message, labelIds, labelNames, message.unread()));
    }

    @Override
    public synchronized void markAsRead(String messageId) {
        final MailMessage message = messages.get(messageId);
        if (message != null && message.unread()) {
            store(replaceLabels(message, message.labelIds(), message.labelNames(), false));
        }
    }

    /**
     * Records the reply against the original, which is what the activity log's "replied" action
     * refers to.
     */
    @Override
    public synchronized String reply(MailMessage original, OutgoingMessage reply) {
        final String id = "reply-" + replySequence.incrementAndGet();
        sentReplies.add(new SentReply(id, original.id(), original.subjectOrEmpty(),
                recipientsOf(reply), reply.subject(), bodyOf(reply), Instant.now()));
        return id;
    }

    @Override
    public synchronized String send(OutgoingMessage message) {
        final String id = "sent-" + replySequence.incrementAndGet();
        sentReplies.add(new SentReply(id, null, null, recipientsOf(message), message.subject(),
                bodyOf(message), Instant.now()));
        return id;
    }

    // ── Demo controls ─────────────────────────────────────────────────────────

    /**
     * Drops an incoming message into the inbox, as a real delivery would.
     *
     * <p>The caller supplies everything except the identity and the inbox label, which this
     * method assigns so that injected samples cannot collide — the pipeline keys idempotency on
     * {@code (accountId, messageId)}, and two samples sharing an id would make the second look
     * already processed and be skipped, which looks like a bug during a demo.
     *
     * @param builder a part-built message; the id it was created with is replaced
     * @return the stored message
     */
    public synchronized MailMessage deliver(MailMessage.Builder builder) {
        final MailMessage draft = builder.build();
        final String id = "msg-" + messageSequence.incrementAndGet();
        final MailLabel inbox = ensureLabel(INBOX);

        final Set<String> labelIds = new LinkedHashSet<>(draft.labelIds());
        final Set<String> labelNames = new LinkedHashSet<>(draft.labelNames());
        labelIds.add(inbox.id());
        labelNames.add(inbox.name());

        final MailMessage delivered = new MailMessage(id,
                draft.threadId() == null ? "thread-" + id : draft.threadId(),
                draft.subject(), draft.from(), draft.to(), draft.cc(), draft.replyTo(),
                draft.sentAt() == null ? Instant.now() : draft.sentAt(),
                draft.textBody(), draft.htmlBody(), draft.snippet(),
                labelIds, labelNames, draft.attachments(), draft.headers(), true);

        store(delivered);
        return delivered;
    }

    /** @return every message currently in the mailbox, oldest first */
    public synchronized List<MailMessage> messages() {
        return List.copyOf(messages.values());
    }

    /** @return every message the automation has sent from this mailbox */
    public synchronized List<SentReply> sentReplies() {
        return List.copyOf(sentReplies);
    }

    /** Empties the mailbox so the demo can be run again from a clean slate. */
    public synchronized void clear() {
        messages.clear();
        sentReplies.clear();
        labelsByName.clear();
        ensureLabel(INBOX);
    }

    // ── Internals ─────────────────────────────────────────────────────────────

    private void store(MailMessage message) {
        messages.put(message.id(), message);
    }

    private boolean hasLabel(MailMessage message, String label) {
        final String normalized = normalize(label);
        return message.labelNames().stream().anyMatch(name -> normalize(name).equals(normalized))
                || message.labelIds().contains(label);
    }

    private Optional<String> nameOf(String labelId) {
        return labelsByName.values().stream()
                .filter(label -> label.id().equals(labelId))
                .map(MailLabel::name)
                .findFirst();
    }

    private static MailMessage replaceLabels(MailMessage message, Set<String> labelIds,
            Set<String> labelNames, boolean unread) {
        return new MailMessage(message.id(), message.threadId(), message.subject(), message.from(),
                message.to(), message.cc(), message.replyTo(), message.sentAt(),
                message.textBody(), message.htmlBody(), message.snippet(), labelIds, labelNames,
                message.attachments(), message.headers(), unread);
    }

    private static String recipientsOf(OutgoingMessage message) {
        return message.to().stream()
                .map(MailAddressFormat::format)
                .reduce((left, right) -> left + ", " + right)
                .orElse("");
    }

    private static String bodyOf(OutgoingMessage message) {
        return message.textBody() != null ? message.textBody() : message.htmlBody();
    }

    private static String normalize(String value) {
        return value.trim().toLowerCase(Locale.ROOT);
    }

    /** Keeps the address rendering in one place so the grid and the log agree. */
    private static final class MailAddressFormat {
        static String format(com.holonplatform.mail.MailAddress address) {
            return address.displayName()
                    .map(name -> name + " <" + address.address() + ">")
                    .orElseGet(address::address);
        }
    }

    /**
     * A message the automation sent, kept so the demo can show the outgoing side of the
     * conversation rather than asking the audience to take it on trust.
     */
    public record SentReply(String id, String inReplyToMessageId, String inReplyToSubject,
            String recipients, String subject, String body, Instant sentAt) {
    }
}

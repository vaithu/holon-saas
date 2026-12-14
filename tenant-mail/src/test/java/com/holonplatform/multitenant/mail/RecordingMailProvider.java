package com.holonplatform.multitenant.mail;

import com.holonplatform.mail.MailLabel;
import com.holonplatform.mail.MailMessage;
import com.holonplatform.mail.MailQuery;
import com.holonplatform.mail.OutgoingMessage;
import com.holonplatform.mail.provider.MailProvider;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * A mail provider that owns no mailbox and runs a callback whenever it is asked to fetch.
 *
 * <p>The callback is how the tests observe what the bridge did: it is invoked on the thread and in
 * the tenant context the processor is actually polling under, which is precisely the property the
 * multi-tenant bridge exists to guarantee. Making it throw simulates an unreachable mailbox or a
 * revoked credential.
 */
final class RecordingMailProvider implements MailProvider {

    private final String accountId;
    private final Runnable onFetch;

    RecordingMailProvider(String accountId, Runnable onFetch) {
        this.accountId = accountId;
        this.onFetch = onFetch;
    }

    @Override
    public String getAccountId() {
        return accountId;
    }

    @Override
    public List<MailMessage> fetch(MailQuery query) {
        onFetch.run();
        return List.of();
    }

    @Override
    public Optional<MailMessage> findByHandle(String messageId) {
        return Optional.empty();
    }

    @Override
    public byte[] getAttachmentContent(String messageId, String attachmentId) {
        return new byte[0];
    }

    @Override
    public List<MailLabel> getLabels() {
        return List.of();
    }

    @Override
    public MailLabel ensureLabel(String name) {
        throw new UnsupportedOperationException("not used by these tests");
    }

    @Override
    public void updateLabels(String messageId, Collection<String> addLabelIds,
                             Collection<String> removeLabelIds) {
        throw new UnsupportedOperationException("not used by these tests");
    }

    @Override
    public void markAsRead(String messageId) {
        throw new UnsupportedOperationException("not used by these tests");
    }

    @Override
    public String reply(MailMessage original, OutgoingMessage reply) {
        throw new UnsupportedOperationException("not used by these tests");
    }

    @Override
    public String send(OutgoingMessage message) {
        throw new UnsupportedOperationException("not used by these tests");
    }
}

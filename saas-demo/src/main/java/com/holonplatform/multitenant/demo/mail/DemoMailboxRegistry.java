package com.holonplatform.multitenant.demo.mail;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.mail.TenantMailAccount;
import com.holonplatform.multitenant.mail.TenantMailAccountResolver;
import com.holonplatform.multitenant.mail.TenantMailProviderFactory;
import com.holonplatform.mail.provider.MailProvider;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * F28 — gives every workspace its own mailbox, and keeps it alive between polls.
 *
 * <h2>The two beans a multi-tenant application must supply</h2>
 * <p>{@code tenant-mail} deliberately ships no way of reaching a mailbox, because only the
 * application knows where its tenants' credentials live. It asks for two things:
 * <ul>
 *   <li>a {@link TenantMailAccountResolver}, answering "which mailbox belongs to this tenant?"</li>
 *   <li>a {@link TenantMailProviderFactory}, turning that answer into a live
 *       {@link MailProvider}</li>
 * </ul>
 * <p>This class is both, which is the smallest honest illustration of the contract. A production
 * deployment would resolve the account from {@code tenant-settings} and build a
 * {@code GmailMailProvider} from the tenant's own service account key; nothing else would change.
 *
 * <h2>Why the registry exists</h2>
 * <p>{@code DefaultTenantMailService} caches one processor per tenant and evicts under memory
 * pressure or on failure, so {@link #create} may be called more than once for the same workspace.
 * A fresh {@code DemoMailbox} each time would silently discard the inbox, and the demo would
 * appear to lose messages. Keying the mailboxes here makes the provider's lifetime independent of
 * the processor cache's — which is exactly the property a real provider has, since a Gmail account
 * does not forget its contents when a client is rebuilt.
 *
 * <p>It is also what lets the UI reach into a tenant's mailbox to inject a sample message and to
 * render the inbox, without going through the pipeline.
 */
@Component
public class DemoMailboxRegistry implements TenantMailAccountResolver, TenantMailProviderFactory {

    private final Map<String, DemoMailbox> mailboxesByTenant = new ConcurrentHashMap<>();

    /**
     * Invents a per-tenant mailbox address.
     *
     * <p>Distinct addresses per workspace are the point: the activity log is keyed by
     * {@code (account_id, message_id)}, so two workspaces processing a message with the same id
     * still produce two separate records. Returning one shared address here — which is what
     * {@code SharedTenantMailAccountResolver} does by default — would be the other legitimate
     * topology, where a single mailbox feeds many tenants.
     */
    @Override
    public Optional<TenantMailAccount> resolve(TenantDetails tenant) {
        return Optional.of(TenantMailAccount.of(addressFor(tenant.tenantId()), null));
    }

    /**
     * Returns the tenant's mailbox, creating it on first use.
     *
     * <p>No credentials are read, because {@link DemoMailbox} needs none. A real factory would use
     * {@code account.credentialsLocation()} here.
     */
    @Override
    public MailProvider create(TenantDetails tenant, TenantMailAccount account) {
        return mailboxOf(tenant.tenantId());
    }

    /**
     * Returns the mailbox of a workspace, for the UI.
     *
     * @param tenantId the workspace id
     * @return the mailbox, created if this workspace has not had one yet
     */
    public DemoMailbox mailboxOf(String tenantId) {
        return mailboxesByTenant.computeIfAbsent(tenantId,
                id -> new DemoMailbox(addressFor(id)));
    }

    /** @return the invented mailbox address of a workspace */
    public static String addressFor(String tenantId) {
        return "sales@" + tenantId + ".example.test";
    }
}

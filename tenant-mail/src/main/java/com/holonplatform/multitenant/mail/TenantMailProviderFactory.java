package com.holonplatform.multitenant.mail;

import com.holonplatform.mail.provider.MailProvider;
import com.holonplatform.multitenant.TenantDetails;

/**
 * Builds the {@link MailProvider} that talks to a tenant's mailbox.
 *
 * <p>This is the seam that keeps the bridge provider-agnostic: the multi-tenant machinery knows
 * how to resolve a tenant's {@link TenantMailAccount} and how to bind a tenant context, but it
 * never knows whether the mailbox is Gmail, Graph or IMAP. An application supplies one factory and
 * the rest of the module works unchanged.
 *
 * <p>Instances created here are cached per tenant and reused across polling cycles, so the factory
 * is free to do expensive work such as reading a credentials file or performing an OAuth exchange.
 * It is <strong>not</strong> called on every poll. Providers that hold network resources should
 * implement {@link java.io.Closeable} — the registry closes them on eviction.
 *
 * <p>Implementations must be thread-safe.
 */
@FunctionalInterface
public interface TenantMailProviderFactory {

    /**
     * Creates a mail provider for a tenant's mailbox.
     *
     * @param tenant  the tenant the mailbox belongs to (not null)
     * @param account the resolved mailbox configuration (not null)
     * @return the provider, never {@code null}
     * @throws RuntimeException if the provider cannot be created; the poller isolates the failure
     *                          to this one tenant
     */
    MailProvider create(TenantDetails tenant, TenantMailAccount account);
}

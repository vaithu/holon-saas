package com.holonplatform.multitenant.mail;

import com.holonplatform.multitenant.TenantDetails;

import java.util.List;

/**
 * Decides which tenants the mailbox poller visits on each cycle.
 *
 * <p>Separating selection from polling keeps the expensive part pluggable. The default
 * implementation asks the tenant admin service for every tenant and keeps the ones that are active
 * and (optionally) carry a feature flag, which is correct but does not scale past a few thousand
 * tenants. A large deployment replaces this with a query that returns only tenants with a
 * configured mailbox, or with a shard-aware selector that returns only the tenants this node owns.
 *
 * <p>Implementations are called <em>outside</em> any tenant context — they run against the platform
 * schema — and must be thread-safe.
 */
@FunctionalInterface
public interface TenantMailSelector {

    /**
     * Returns the tenants to poll on this cycle.
     *
     * <p>The returned order is the polling order. Implementations that cannot serve every tenant in
     * one cycle should rotate the order so that no tenant is starved.
     *
     * @return the tenants to poll, never {@code null}
     */
    List<TenantDetails> selectTenants();

    /**
     * @return a selector that never returns a tenant
     */
    static TenantMailSelector none() {
        return List::of;
    }
}

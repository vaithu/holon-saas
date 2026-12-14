package com.holonplatform.multitenant.mail;

import com.holonplatform.multitenant.TenantDetails;

import java.util.Optional;

/**
 * Resolves the mailbox a given tenant automates.
 *
 * <p>This is the extension point a SaaS application implements to say "tenant <em>acme</em> reads
 * mail from <em>sales@acme.example</em> using <em>this</em> credential". Returning
 * {@link Optional#empty()} means the tenant has not configured mailbox automation, and the poller
 * skips it silently — which is the normal state for most tenants on most plans.
 *
 * <p>The bridge ships two implementations:
 * <ul>
 *   <li>a shared-credential one driven by {@code holon.tenant.mail.shared.*}, useful when every
 *       tenant's mail arrives in one inbox distinguished by address or label;</li>
 *   <li>a settings-backed one reading each tenant's own values through the tenant settings
 *       module.</li>
 * </ul>
 *
 * <p>Implementations are called on the polling thread with the tenant context already bound, and
 * must be thread-safe. They should be cheap or cache internally: the poller calls this once per
 * tenant per cycle.
 */
@FunctionalInterface
public interface TenantMailAccountResolver {

    /**
     * Resolves the mailbox configuration for a tenant.
     *
     * @param tenant the tenant (not null)
     * @return the mailbox configuration, or empty when this tenant has no mailbox automation
     */
    Optional<TenantMailAccount> resolve(TenantDetails tenant);

    /**
     * Returns a resolver that consults this one first and falls back to {@code other}.
     *
     * <p>The idiomatic use is per-tenant overrides on top of a shared default:
     * {@code settingsResolver.orElse(sharedResolver)}.
     *
     * @param other the fallback resolver (not null)
     * @return the combined resolver
     */
    default TenantMailAccountResolver orElse(TenantMailAccountResolver other) {
        java.util.Objects.requireNonNull(other, "other must not be null");
        return tenant -> {
            final Optional<TenantMailAccount> resolved = resolve(tenant);
            return resolved.isPresent() ? resolved : other.resolve(tenant);
        };
    }

    /**
     * @return a resolver that never resolves a mailbox
     */
    static TenantMailAccountResolver none() {
        return tenant -> Optional.empty();
    }
}

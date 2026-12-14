package com.holonplatform.multitenant.mail.internal;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.mail.TenantMailAccount;
import com.holonplatform.multitenant.mail.TenantMailAccountResolver;
import com.holonplatform.multitenant.mail.config.TenantMailProperties;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Resolves every tenant to the same mailbox, configured under {@code holon.tenant.mail.shared}.
 *
 * <p>Used when all tenants' mail arrives in one operational inbox and is separated downstream — by
 * recipient address, by label, or by something a routing rule can see. The resolved account carries
 * the tenant id as an attribute so that a provider factory or customizer can still narrow the query
 * per tenant, for example by adding {@code to:} or {@code label:} terms.
 *
 * <p>When no shared mailbox is configured this resolves nothing, so the poller simply finds no work
 * rather than failing.
 */
public class SharedTenantMailAccountResolver implements TenantMailAccountResolver {

    /** Attribute carrying the tenant identifier on accounts produced by this resolver. */
    public static final String TENANT_ID_ATTRIBUTE = "tenantId";

    private final TenantMailProperties.Shared shared;

    /**
     * @param shared the shared mailbox configuration (not null)
     */
    public SharedTenantMailAccountResolver(TenantMailProperties.Shared shared) {
        this.shared = Objects.requireNonNull(shared, "shared must not be null");
    }

    @Override
    public Optional<TenantMailAccount> resolve(TenantDetails tenant) {
        if (!shared.isConfigured()) {
            return Optional.empty();
        }
        return Optional.of(new TenantMailAccount(
                shared.getAccountId(),
                shared.getCredentialsLocation(),
                shared.getDelegatedUser(),
                Map.of(TENANT_ID_ATTRIBUTE, tenant.tenantId())));
    }
}

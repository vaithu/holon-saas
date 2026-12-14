package com.holonplatform.multitenant.mail;

import com.holonplatform.mail.processor.MailProcessor;
import com.holonplatform.multitenant.TenantDetails;

/**
 * Configures the {@link MailProcessor} built for a tenant.
 *
 * <p>The bridge builds the processor and wires in the provider, the store and the polling defaults;
 * everything that is actually <em>business</em> logic — the classifier, the routes, the handlers —
 * comes from customizers. This is where an application says "quotation requests go to this
 * handler", and it can say something different per tenant, per plan or per feature flag by
 * inspecting the {@link TenantDetails} argument.
 *
 * <p>Multiple customizers may be registered; they are applied in {@code @Order} sequence against
 * the same builder.
 *
 * <p>Customizers are invoked once per tenant, when that tenant's processor is first built, with the
 * tenant context already bound. They must be thread-safe.
 */
@FunctionalInterface
public interface TenantMailProcessorCustomizer {

    /**
     * Applies tenant-specific configuration to a processor under construction.
     *
     * @param tenant  the tenant the processor is being built for (not null)
     * @param account the tenant's mailbox configuration (not null)
     * @param builder the processor builder to configure (not null)
     */
    void customize(TenantDetails tenant, TenantMailAccount account, MailProcessor.Builder builder);
}

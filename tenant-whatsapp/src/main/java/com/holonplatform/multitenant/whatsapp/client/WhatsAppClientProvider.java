package com.holonplatform.multitenant.whatsapp.client;

/**
 * Resolves the {@link WhatsAppCloudApiClient} to use for a tenant.
 *
 * <p>Implementations must fail closed — throw
 * {@link com.holonplatform.multitenant.whatsapp.exception.WhatsAppNotConfiguredException}
 * when no usable credentials are configured for the tenant, rather than returning {@code null}
 * or a no-op client.</p>
 */
@FunctionalInterface
public interface WhatsAppClientProvider {

    /**
     * Returns the Cloud API client for the given tenant.
     *
     * @param tenantId tenant identifier
     * @return a configured client; never {@code null}
     * @throws com.holonplatform.multitenant.whatsapp.exception.WhatsAppNotConfiguredException
     *         when the module/tenant is not configured
     */
    WhatsAppCloudApiClient clientFor(String tenantId);
}

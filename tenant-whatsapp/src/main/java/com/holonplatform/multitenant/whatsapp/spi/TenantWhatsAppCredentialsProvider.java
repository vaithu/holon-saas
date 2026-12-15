package com.holonplatform.multitenant.whatsapp.spi;

import com.holonplatform.multitenant.whatsapp.client.WhatsAppCredentials;

import java.util.Optional;

/**
 * SPI for per-tenant WhatsApp credentials, used when
 * {@code holon.tenant.whatsapp.mode=DEDICATED}.
 *
 * <p>Expose an implementation as a Spring bean; the auto-configuration will resolve each
 * tenant's Cloud API client from it. Returning an empty {@code Optional} makes the operation
 * fail with
 * {@link com.holonplatform.multitenant.whatsapp.exception.WhatsAppNotConfiguredException}.</p>
 */
@FunctionalInterface
public interface TenantWhatsAppCredentialsProvider {

    /**
     * Returns the WhatsApp credentials configured for the given tenant.
     *
     * @param tenantId tenant identifier
     * @return the tenant's credentials, or empty when the tenant is not configured
     */
    Optional<WhatsAppCredentials> getCredentials(String tenantId);
}

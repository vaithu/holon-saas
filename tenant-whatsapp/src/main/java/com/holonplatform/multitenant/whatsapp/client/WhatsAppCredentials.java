package com.holonplatform.multitenant.whatsapp.client;

/**
 * Per-tenant Meta WhatsApp Cloud API credentials, returned by
 * {@link com.holonplatform.multitenant.whatsapp.spi.TenantWhatsAppCredentialsProvider} in
 * DEDICATED mode.
 *
 * @param phoneNumberId Meta Phone Number ID
 * @param wabaId        WhatsApp Business Account ID (may be {@code null} if only sending)
 * @param accessToken   Meta System User access token
 */
public record WhatsAppCredentials(String phoneNumberId, String wabaId, String accessToken) {
}

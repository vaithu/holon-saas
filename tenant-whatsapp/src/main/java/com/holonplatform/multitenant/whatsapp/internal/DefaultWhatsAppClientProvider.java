package com.holonplatform.multitenant.whatsapp.internal;

import com.holonplatform.multitenant.whatsapp.client.WhatsAppClientProvider;
import com.holonplatform.multitenant.whatsapp.client.WhatsAppCloudApiClient;
import com.holonplatform.multitenant.whatsapp.client.WhatsAppCredentials;
import com.holonplatform.multitenant.whatsapp.config.TenantWhatsAppProperties;
import com.holonplatform.multitenant.whatsapp.exception.WhatsAppNotConfiguredException;
import com.holonplatform.multitenant.whatsapp.spi.TenantWhatsAppCredentialsProvider;

import java.util.Objects;

/**
 * Default {@link WhatsAppClientProvider}: builds a shared client from
 * {@code holon.tenant.whatsapp.shared.*} in SHARED mode, or resolves per-tenant credentials
 * from a {@link TenantWhatsAppCredentialsProvider} in DEDICATED mode.
 *
 * <p>Fails closed: throws {@link WhatsAppNotConfiguredException} whenever the required
 * credentials are missing.</p>
 */
public class DefaultWhatsAppClientProvider implements WhatsAppClientProvider {

    private final TenantWhatsAppProperties properties;
    private final TenantWhatsAppCredentialsProvider credentialsProvider;
    private volatile WhatsAppCloudApiClient sharedClient;

    public DefaultWhatsAppClientProvider(TenantWhatsAppProperties properties,
                                         TenantWhatsAppCredentialsProvider credentialsProvider) {
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.credentialsProvider = credentialsProvider;
    }

    @Override
    public WhatsAppCloudApiClient clientFor(String tenantId) {
        TenantWhatsAppProperties.Mode mode = properties.getMode() != null
                ? properties.getMode()
                : TenantWhatsAppProperties.Mode.SHARED;

        if (mode == TenantWhatsAppProperties.Mode.DEDICATED) {
            if (credentialsProvider == null) {
                throw new WhatsAppNotConfiguredException(tenantId);
            }
            WhatsAppCredentials credentials = credentialsProvider.getCredentials(tenantId)
                    .orElseThrow(() -> new WhatsAppNotConfiguredException(tenantId));
            if (isBlank(credentials.phoneNumberId()) || isBlank(credentials.accessToken())) {
                throw new WhatsAppNotConfiguredException(tenantId);
            }
            return new WhatsAppCloudApiClient(
                    credentials.phoneNumberId(),
                    credentials.wabaId(),
                    credentials.accessToken(),
                    properties.getApiVersion());
        }

        WhatsAppCloudApiClient client = sharedClient;
        if (client != null) {
            return client;
        }
        TenantWhatsAppProperties.SharedCredentials creds = properties.getShared();
        if (creds == null || isBlank(creds.getAccessToken()) || isBlank(creds.getPhoneNumberId())) {
            throw new WhatsAppNotConfiguredException(tenantId);
        }
        synchronized (this) {
            if (sharedClient == null) {
                sharedClient = new WhatsAppCloudApiClient(
                        creds.getPhoneNumberId(),
                        creds.getWabaId(),
                        creds.getAccessToken(),
                        properties.getApiVersion());
            }
            return sharedClient;
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}

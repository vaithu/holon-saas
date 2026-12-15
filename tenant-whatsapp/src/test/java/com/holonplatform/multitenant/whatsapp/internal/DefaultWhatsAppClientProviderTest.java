package com.holonplatform.multitenant.whatsapp.internal;

import com.holonplatform.multitenant.whatsapp.client.WhatsAppClientProvider;
import com.holonplatform.multitenant.whatsapp.client.WhatsAppCloudApiClient;
import com.holonplatform.multitenant.whatsapp.client.WhatsAppCredentials;
import com.holonplatform.multitenant.whatsapp.config.TenantWhatsAppProperties;
import com.holonplatform.multitenant.whatsapp.exception.WhatsAppNotConfiguredException;
import com.holonplatform.multitenant.whatsapp.spi.TenantWhatsAppCredentialsProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DefaultWhatsAppClientProviderTest {

    @Test
    @DisplayName("SHARED mode fails closed when credentials are missing")
    void sharedMode_unconfigured_throws() {
        TenantWhatsAppProperties properties = new TenantWhatsAppProperties();
        WhatsAppClientProvider provider = new DefaultWhatsAppClientProvider(properties, null);

        assertThatThrownBy(() -> provider.clientFor("acme"))
                .isInstanceOf(WhatsAppNotConfiguredException.class);
    }

    @Test
    @DisplayName("SHARED mode builds one cached client using the configured api-version")
    void sharedMode_configured_buildsClient() {
        TenantWhatsAppProperties properties = new TenantWhatsAppProperties();
        properties.setApiVersion("v23.0");
        properties.getShared().setAccessToken("token");
        properties.getShared().setPhoneNumberId("123");
        properties.getShared().setWabaId("456");
        WhatsAppClientProvider provider = new DefaultWhatsAppClientProvider(properties, null);

        WhatsAppCloudApiClient first = provider.clientFor("tenant-a");
        WhatsAppCloudApiClient second = provider.clientFor("tenant-b");

        assertThat(first).isNotNull();
        assertThat(first).isSameAs(second);
        assertThat(first.getBaseUrl()).isEqualTo("https://graph.facebook.com/v23.0");
    }

    @Test
    @DisplayName("DEDICATED mode fails closed without a credentials provider")
    void dedicatedMode_noProvider_throws() {
        TenantWhatsAppProperties properties = new TenantWhatsAppProperties();
        properties.setMode(TenantWhatsAppProperties.Mode.DEDICATED);
        WhatsAppClientProvider provider = new DefaultWhatsAppClientProvider(properties, null);

        assertThatThrownBy(() -> provider.clientFor("acme"))
                .isInstanceOf(WhatsAppNotConfiguredException.class);
    }

    @Test
    @DisplayName("DEDICATED mode fails closed when the provider has no credentials for the tenant")
    void dedicatedMode_noCredentials_throws() {
        TenantWhatsAppProperties properties = new TenantWhatsAppProperties();
        properties.setMode(TenantWhatsAppProperties.Mode.DEDICATED);
        TenantWhatsAppCredentialsProvider creds = tenantId -> Optional.empty();
        WhatsAppClientProvider provider = new DefaultWhatsAppClientProvider(properties, creds);

        assertThatThrownBy(() -> provider.clientFor("acme"))
                .isInstanceOf(WhatsAppNotConfiguredException.class);
    }

    @Test
    @DisplayName("DEDICATED mode resolves the client per tenant")
    void dedicatedMode_resolvesTenantCredentials() {
        TenantWhatsAppProperties properties = new TenantWhatsAppProperties();
        properties.setMode(TenantWhatsAppProperties.Mode.DEDICATED);
        properties.setApiVersion("v22.0");
        TenantWhatsAppCredentialsProvider creds = tenantId -> Optional.of(
                new WhatsAppCredentials("phone-" + tenantId, "waba-" + tenantId, "token-" + tenantId));
        WhatsAppClientProvider provider = new DefaultWhatsAppClientProvider(properties, creds);

        WhatsAppCloudApiClient a = provider.clientFor("acme");
        WhatsAppCloudApiClient b = provider.clientFor("globex");

        assertThat(a).isNotNull();
        assertThat(b).isNotNull();
        assertThat(a).isNotSameAs(b);
        assertThat(a.getBaseUrl()).isEqualTo("https://graph.facebook.com/v22.0");
    }
}

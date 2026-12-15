package com.holonplatform.multitenant.whatsapp.client;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class WhatsAppCloudApiClientTest {

    @Test
    @DisplayName("apiVersion configures the Graph API base URL")
    void apiVersion_configuresBaseUrl() {
        WhatsAppCloudApiClient client = new WhatsAppCloudApiClient("phone", "waba", "token", "v22.0");
        assertThat(client.getBaseUrl()).isEqualTo("https://graph.facebook.com/v22.0");
    }

    @Test
    @DisplayName("blank/absent apiVersion falls back to v21.0")
    void apiVersion_defaultsWhenBlank() {
        assertThat(new WhatsAppCloudApiClient("phone", "waba", "token").getBaseUrl())
                .isEqualTo("https://graph.facebook.com/v21.0");
        assertThat(new WhatsAppCloudApiClient("phone", "waba", "token", " ").getBaseUrl())
                .isEqualTo("https://graph.facebook.com/v21.0");
    }
}

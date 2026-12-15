package com.holonplatform.multitenant.whatsapp.webhook;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.whatsapp.TenantWhatsAppService;
import com.holonplatform.multitenant.whatsapp.config.TenantWhatsAppProperties;
import com.holonplatform.multitenant.whatsapp.exception.WhatsAppException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class WhatsAppWebhookControllerTest {

    private static final String APP_SECRET = "test-app-secret";
    private static final String PAYLOAD = "{\"entry\":[{\"changes\":[{\"value\":{\"metadata\":"
            + "{\"phone_number_id\":\"123\"},\"messages\":[{\"from\":\"15551234567\","
            + "\"id\":\"wamid.in.1\",\"type\":\"text\",\"text\":{\"body\":\"hi\"}}]}}]}]}";
    private static final String UNMAPPED_PAYLOAD = "{\"entry\":[{\"changes\":[{\"value\":{\"metadata\":"
            + "{\"phone_number_id\":\"999\"},\"messages\":[{\"from\":\"15551234567\","
            + "\"id\":\"wamid.in.2\",\"type\":\"text\",\"text\":{\"body\":\"hi\"}}]}}]}]}";

    private TenantWhatsAppProperties configuredProperties() {
        TenantWhatsAppProperties properties = new TenantWhatsAppProperties();
        properties.getWebhook().setVerifyToken("verify-me");
        properties.getWebhook().setAppSecret(APP_SECRET);
        properties.getWebhook().getPhoneNumberTenantMap().put("123", "acme");
        return properties;
    }

    private static String sign(String payload, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] bytes = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            hex.append(String.format("%02x", b));
        }
        return "sha256=" + hex;
    }

    @Test
    @DisplayName("GET verification succeeds only when a verify token is configured and matches")
    void verify_requiresConfiguredVerifyToken() {
        TenantWhatsAppProperties properties = configuredProperties();
        WhatsAppWebhookController controller = new WhatsAppWebhookController(mock(TenantWhatsAppService.class), properties);

        ResponseEntity<String> ok = controller.verify("subscribe", "verify-me", "challenge-1");
        assertThat(ok.getStatusCode().value()).isEqualTo(200);
        assertThat(ok.getBody()).isEqualTo("challenge-1");

        properties.getWebhook().setVerifyToken(null);
        ResponseEntity<String> rejected = controller.verify("subscribe", "verify-me", "challenge-1");
        assertThat(rejected.getStatusCode().value()).isEqualTo(403);
    }

    @Test
    @DisplayName("POST is rejected when app-secret is not configured (fail closed)")
    void receive_rejectsWhenAppSecretMissing() throws Exception {
        TenantWhatsAppProperties properties = configuredProperties();
        properties.getWebhook().setAppSecret(null);
        TenantWhatsAppService service = mock(TenantWhatsAppService.class);
        WhatsAppWebhookController controller = new WhatsAppWebhookController(service, properties);

        ResponseEntity<Void> response = controller.receive(PAYLOAD, null, sign(PAYLOAD, APP_SECRET));

        assertThat(response.getStatusCode().value()).isEqualTo(403);
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("POST is rejected when the signature is invalid")
    void receive_rejectsInvalidSignature() throws Exception {
        TenantWhatsAppService service = mock(TenantWhatsAppService.class);
        WhatsAppWebhookController controller = new WhatsAppWebhookController(service, configuredProperties());

        ResponseEntity<Void> response = controller.receive(PAYLOAD, null, "sha256=deadbeef");

        assertThat(response.getStatusCode().value()).isEqualTo(403);
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("valid POST resolves the tenant from phone-number-id mapping and binds it")
    void receive_resolvesTenantFromPhoneNumberId() throws Exception {
        TenantWhatsAppService service = mock(TenantWhatsAppService.class);
        doAnswer(inv -> {
            assertThat(TenantContext.peekTenantId()).isEqualTo("acme");
            return null;
        }).when(service).processWebhookPayload("acme", PAYLOAD);
        WhatsAppWebhookController controller = new WhatsAppWebhookController(service, configuredProperties());

        ResponseEntity<Void> response = controller.receive(PAYLOAD, null, sign(PAYLOAD, APP_SECRET));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        verify(service).processWebhookPayload("acme", PAYLOAD);
        assertThat(TenantContext.peekTenantId()).isNull();
    }

    @Test
    @DisplayName("tenantId query parameter is ignored unless legacy fallback is explicitly enabled")
    void receive_queryParamIgnoredByDefault() throws Exception {
        TenantWhatsAppService service = mock(TenantWhatsAppService.class);
        WhatsAppWebhookController controller = new WhatsAppWebhookController(service, configuredProperties());

        ResponseEntity<Void> response = controller.receive(UNMAPPED_PAYLOAD, "acme", sign(UNMAPPED_PAYLOAD, APP_SECRET));

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("tenantId query parameter is accepted when legacy fallback is enabled")
    void receive_queryParamAcceptedWhenLegacyEnabled() throws Exception {
        TenantWhatsAppProperties properties = configuredProperties();
        properties.getWebhook().setAllowTenantIdQueryParam(true);
        TenantWhatsAppService service = mock(TenantWhatsAppService.class);
        WhatsAppWebhookController controller = new WhatsAppWebhookController(service, properties);

        ResponseEntity<Void> response = controller.receive(UNMAPPED_PAYLOAD, "acme", sign(UNMAPPED_PAYLOAD, APP_SECRET));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        verify(service).processWebhookPayload("acme", UNMAPPED_PAYLOAD);
    }

    @Test
    @DisplayName("a tenant hint that contradicts the phone-number-id mapping is rejected")
    void receive_rejectsContradictingHint() throws Exception {
        TenantWhatsAppService service = mock(TenantWhatsAppService.class);
        WhatsAppWebhookController controller = new WhatsAppWebhookController(service, configuredProperties());

        ResponseEntity<Void> response = controller.receive(PAYLOAD, "globex", sign(PAYLOAD, APP_SECRET));

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("processing failures are surfaced as HTTP 500 instead of being swallowed")
    void receive_surfacesProcessingFailure() throws Exception {
        TenantWhatsAppService service = mock(TenantWhatsAppService.class);
        doThrow(new WhatsAppException("boom")).when(service).processWebhookPayload("acme", PAYLOAD);
        WhatsAppWebhookController controller = new WhatsAppWebhookController(service, configuredProperties());

        ResponseEntity<Void> response = controller.receive(PAYLOAD, null, sign(PAYLOAD, APP_SECRET));

        assertThat(response.getStatusCode().value()).isEqualTo(500);
    }
}

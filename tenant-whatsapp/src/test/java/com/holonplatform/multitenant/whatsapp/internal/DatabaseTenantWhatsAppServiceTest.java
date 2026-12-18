package com.holonplatform.multitenant.whatsapp.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.exception.TenantMismatchException;
import com.holonplatform.multitenant.whatsapp.TenantWhatsAppService;
import com.holonplatform.multitenant.whatsapp.WhatsAppConversationType;
import com.holonplatform.multitenant.whatsapp.WhatsAppDeliveryStatus;
import com.holonplatform.multitenant.whatsapp.WhatsAppMessage;
import com.holonplatform.multitenant.whatsapp.WhatsAppTemplate;
import com.holonplatform.multitenant.whatsapp.client.WhatsAppCloudApiClient;
import com.holonplatform.multitenant.whatsapp.config.TenantWhatsAppProperties;
import com.holonplatform.multitenant.whatsapp.exception.WhatsAppConversationWindowClosedException;
import com.holonplatform.multitenant.whatsapp.exception.WhatsAppException;
import com.holonplatform.multitenant.whatsapp.exception.WhatsAppNotConfiguredException;
import com.holonplatform.multitenant.whatsapp.exception.WhatsAppQuotaExceededException;
import com.holonplatform.multitenant.whatsapp.service.ConversationWindowTracker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.TransactionStatus;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DatabaseTenantWhatsAppServiceTest {

    private ConversationWindowTracker tracker;
    private WhatsAppMessageDatastoreHelper helper;
    private TenantWhatsAppProperties properties;
    private ObjectMapper objectMapper;
    private WhatsAppCloudApiClient client;

    @BeforeEach
    void setUp() {
        tracker = mock(ConversationWindowTracker.class);
        helper = mock(WhatsAppMessageDatastoreHelper.class);
        properties = new TenantWhatsAppProperties();
        objectMapper = JsonMapper.builder().build();
        client = mock(WhatsAppCloudApiClient.class);
        when(helper.save(any(WhatsAppMessage.class))).thenAnswer(inv -> inv.getArgument(0));
        // Every operation is tenant-scoped and refuses a caller-supplied tenant id when nothing is
        // bound (the webhook controller binds the resolved tenant before calling in), so a test
        // starts with the tenant it acts on.
        TenantContext.set(TenantDetails.builder("acme").build());
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private DatabaseTenantWhatsAppService service() {
        return new DatabaseTenantWhatsAppService(tracker, helper, properties, objectMapper,
                tenantId -> client, null);
    }

    private DatabaseTenantWhatsAppService service(TransactionOperations tx) {
        return new DatabaseTenantWhatsAppService(tracker, helper, properties, objectMapper,
                tenantId -> client, tx);
    }

    @Test
    @DisplayName("tenant-scoped methods reject a tenantId that does not match the bound tenant")
    void tenantMismatch_isRejected() {
        TenantContext.set(TenantDetails.builder("tenant-a").build());

        assertThatThrownBy(() -> service().listMessages("tenant-b", 0, 10))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service().sendTextMessage("tenant-b", "+15551234567", "hi"))
                .isInstanceOf(TenantMismatchException.class);

        verify(helper, never()).findByTenantId(anyString());
        verify(client, never()).sendText(anyString(), anyString());
    }

    @Test
    @DisplayName("sendTextMessage fails closed when no credentials are configured")
    void sendTextMessage_unconfigured_throws() {
        DatabaseTenantWhatsAppService service = new DatabaseTenantWhatsAppService(
                tracker, helper, properties, objectMapper,
                new DefaultWhatsAppClientProvider(properties, null), null);

        assertThatThrownBy(() -> service.sendTextMessage("acme", "+15551234567", "hi"))
                .isInstanceOf(WhatsAppNotConfiguredException.class);
        verify(helper, never()).save(any(WhatsAppMessage.class));
    }

    @Test
    @DisplayName("sendTextMessage throws when no 24-hour service window is open (no silent QUEUED)")
    void sendTextMessage_noWindow_throws() {
        when(tracker.hasOpenFreeWindow("acme", "+15551234567")).thenReturn(false);

        assertThatThrownBy(() -> service().sendTextMessage("acme", "+15551234567", "hi"))
                .isInstanceOf(WhatsAppConversationWindowClosedException.class);

        verify(client, never()).sendText(anyString(), anyString());
        verify(helper, never()).save(any(WhatsAppMessage.class));
    }

    @Test
    @DisplayName("sendTextMessage inside an open window calls Meta and persists SENT")
    void sendTextMessage_withOpenWindow_sendsAndPersists() {
        when(tracker.hasOpenFreeWindow("acme", "+15551234567")).thenReturn(true);
        when(client.sendText("+15551234567", "hi")).thenReturn("wamid.1");

        WhatsAppMessage message = service().sendTextMessage("acme", "+15551234567", "hi");

        assertThat(message.status()).isEqualTo(WhatsAppDeliveryStatus.SENT);
        assertThat(message.messageId()).isEqualTo("wamid.1");
        assertThat(message.tenantId()).isEqualTo("acme");
        assertThat(message.conversationType()).isEqualTo(WhatsAppConversationType.SERVICE);
        verify(helper).save(message);
        verify(tracker).recordOutboundMessage("acme", "+15551234567");
    }

    @Test
    @DisplayName("remote Meta HTTP call runs outside the database transaction")
    void sendTextMessage_remoteCallOutsideTransaction() {
        AtomicBoolean inTx = new AtomicBoolean(false);
        TransactionStatus status = mock(TransactionStatus.class);
        TransactionOperations tx = new TransactionOperations() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                boolean previous = inTx.get();
                inTx.set(true);
                try {
                    return action.doInTransaction(status);
                } finally {
                    inTx.set(previous);
                }
            }
        };
        when(tracker.hasOpenFreeWindow("acme", "+15551234567")).thenReturn(true);
        AtomicBoolean remoteSawNoTx = new AtomicBoolean(false);
        when(client.sendText("+15551234567", "hi")).thenAnswer(inv -> {
            remoteSawNoTx.set(!inTx.get());
            return "wamid.2";
        });
        when(helper.save(any(WhatsAppMessage.class))).thenAnswer(inv -> {
            assertThat(inTx.get()).isTrue();
            return inv.getArgument(0);
        });

        WhatsAppMessage message = service(tx).sendTextMessage("acme", "+15551234567", "hi");

        assertThat(remoteSawNoTx.get()).isTrue();
        assertThat(message.status()).isEqualTo(WhatsAppDeliveryStatus.SENT);
    }

    @Test
    @DisplayName("marketing quota uses the configured plan limit for the operation's tenant")
    void marketingQuota_usesConfiguredLimit() {
        properties.getPlanMarketingLimits().put("FREE", 0);
        TenantContext.set(TenantDetails.builder("acme").plan(TenantPlan.FREE).build());
        when(client.fetchTemplates()).thenReturn(List.of(new WhatsAppTemplate(
                "promo", "en_US", WhatsAppConversationType.MARKETING, "APPROVED", List.of(), null)));
        when(helper.findByTenantIdAndCreatedAtBetween(anyString(), any(Instant.class), any(Instant.class)))
                .thenReturn(List.of());

        assertThatThrownBy(() -> service().sendTemplateMessage(
                "acme", "+15551234567", "promo", "en_US", Map.of()))
                .isInstanceOf(WhatsAppQuotaExceededException.class);

        verify(client, never()).sendTemplate(anyString(), anyString(), anyString(), anyList());
    }

    @Test
    @DisplayName("webhook processing is idempotent for a redelivered message")
    void processWebhookPayload_isIdempotent() {
        Map<String, WhatsAppMessage> store = new ConcurrentHashMap<>();
        when(helper.save(any(WhatsAppMessage.class))).thenAnswer(inv -> {
            WhatsAppMessage message = inv.getArgument(0);
            store.put(message.getLocalId(), message);
            return message;
        });
        when(helper.findByMessageId(anyString(), anyString())).thenAnswer(inv -> {
            String tenantId = inv.getArgument(0);
            String metaId = inv.getArgument(1);
            return store.values().stream()
                    .filter(m -> tenantId.equals(m.tenantId()) && metaId.equals(m.messageId()))
                    .findFirst();
        });
        String payload = "{\"entry\":[{\"changes\":[{\"value\":{\"metadata\":"
                + "{\"display_phone_number\":\"15550001111\",\"phone_number_id\":\"123\"},"
                + "\"messages\":[{\"from\":\"15551234567\",\"id\":\"wamid.in.1\","
                + "\"type\":\"text\",\"text\":{\"body\":\"hi\"}}]}}]}]}";

        service().processWebhookPayload("acme", payload);
        service().processWebhookPayload("acme", payload);

        verify(helper, times(1)).save(any(WhatsAppMessage.class));
        verify(tracker, times(1)).registerInboundMessage("acme", "15551234567");
    }

    @Test
    @DisplayName("webhook processing failures are surfaced, not swallowed")
    void processWebhookPayload_invalidPayload_throws() {
        assertThatThrownBy(() -> service().processWebhookPayload("acme", "not-json"))
                .isInstanceOf(WhatsAppException.class);
    }

    @Test
    @DisplayName("listTemplates fails closed when unconfigured")
    void listTemplates_unconfigured_throws() {
        DatabaseTenantWhatsAppService service = new DatabaseTenantWhatsAppService(
                tracker, helper, properties, objectMapper,
                new DefaultWhatsAppClientProvider(properties, null), null);

        assertThatThrownBy(() -> service.listTemplates("acme"))
                .isInstanceOf(WhatsAppNotConfiguredException.class);
    }
}

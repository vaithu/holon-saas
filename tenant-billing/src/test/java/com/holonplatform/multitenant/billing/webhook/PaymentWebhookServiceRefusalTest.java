package com.holonplatform.multitenant.billing.webhook;

import com.holonplatform.multitenant.billing.TenantBillingService;
import com.holonplatform.multitenant.billing.dunning.DunningService;
import com.holonplatform.multitenant.billing.internal.InvoiceDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.WebhookEventLogDatastoreHelper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Refusal-path tests for {@link PaymentWebhookService}.
 *
 * <p>Everything that happens <em>before</em> the tenant is bound is covered here: an unverified or
 * unknown event must be refused with zero side effects. These are the checks that keep an
 * attacker — or a provider delivering an event type the application does not understand — from
 * touching invoice, dunning or dedup state. The apply/ordering paths need a tenant context and a
 * transactional datastore and are covered by the integration tests of the consuming application.
 */
class PaymentWebhookServiceRefusalTest {

    private final WebhookSignatureVerifier verifier = mock(WebhookSignatureVerifier.class);
    private final WebhookEventLogDatastoreHelper eventLogHelper = mock(WebhookEventLogDatastoreHelper.class);
    private final InvoiceDatastoreHelper invoiceHelper = mock(InvoiceDatastoreHelper.class);
    private final TenantBillingService billingService = mock(TenantBillingService.class);
    private final DunningService dunningService = mock(DunningService.class);

    private final PaymentWebhookRequest request = new PaymentWebhookRequest("stripe",
            "{\"id\":\"evt_1\"}", Map.of());

    private PaymentWebhookService service(PaymentWebhookEventParser parser) {
        return new PaymentWebhookService(verifier, parser, null, eventLogHelper, invoiceHelper,
                billingService, dunningService, null);
    }

    private PaymentWebhookEvent event(String providerId) {
        return new PaymentWebhookEvent(providerId, "evt_1", PaymentWebhookEventType.INVOICE_PAID,
                "acme", "inv-1", Instant.parse("2025-01-01T12:00:00Z"));
    }

    @Test
    @DisplayName("an unverified request is refused before anything is parsed or persisted")
    void handle_unverified_refusesWithNoSideEffects() {
        when(verifier.verify(any())).thenReturn(false);

        WebhookHandleResult result = service(r -> event("stripe")).handle(request);

        assertThat(result.outcome()).isEqualTo(WebhookOutcome.REFUSED_UNVERIFIED);
        assertThat(result.outcome().isRefused()).isTrue();
        assertThat(result.eventId()).isNull();
        assertThat(result.message()).contains("signature");
        verifyNoInteractions(eventLogHelper, invoiceHelper, billingService, dunningService);
    }

    @Test
    @DisplayName("a verifier that throws is treated as a verification failure, not a crash")
    void handle_verifierThrows_refuses() {
        when(verifier.verify(any())).thenThrow(new IllegalStateException("secret store down"));

        WebhookHandleResult result = service(r -> event("stripe")).handle(request);

        assertThat(result.outcome()).isEqualTo(WebhookOutcome.REFUSED_UNVERIFIED);
        verifyNoInteractions(eventLogHelper, invoiceHelper, billingService, dunningService);
    }

    @Test
    @DisplayName("with no parser configured every verified event is refused as unknown")
    void handle_noParser_refusesAsUnknownEvent() {
        when(verifier.verify(any())).thenReturn(true);

        WebhookHandleResult result = service(null).handle(request);

        assertThat(result.outcome()).isEqualTo(WebhookOutcome.REFUSED_UNKNOWN_EVENT);
        assertThat(result.message()).contains("PaymentWebhookEventParser");
        verifyNoInteractions(eventLogHelper, invoiceHelper, billingService, dunningService);
    }

    @Test
    @DisplayName("a parser that rejects the event type produces REFUSED_UNKNOWN_EVENT")
    void handle_parserRejectsEventType_refuses() {
        when(verifier.verify(any())).thenReturn(true);
        PaymentWebhookEventParser parser = r -> {
            throw new UnknownWebhookEventException("Unsupported event type customer.created");
        };

        WebhookHandleResult result = service(parser).handle(request);

        assertThat(result.outcome()).isEqualTo(WebhookOutcome.REFUSED_UNKNOWN_EVENT);
        assertThat(result.message()).contains("Unsupported event type");
        verifyNoInteractions(eventLogHelper, invoiceHelper, billingService, dunningService);
    }

    @Test
    @DisplayName("a malformed payload fails without recording anything")
    void handle_malformedPayload_fails() {
        when(verifier.verify(any())).thenReturn(true);
        PaymentWebhookEventParser parser = r -> {
            throw new IllegalArgumentException("missing event id");
        };

        WebhookHandleResult result = service(parser).handle(request);

        assertThat(result.outcome()).isEqualTo(WebhookOutcome.FAILED);
        assertThat(result.message()).contains("missing event id");
        verifyNoInteractions(eventLogHelper, invoiceHelper, billingService, dunningService);
    }

    @Test
    @DisplayName("a parser returning no event fails rather than being treated as a no-op")
    void handle_parserReturnsNull_fails() {
        when(verifier.verify(any())).thenReturn(true);

        WebhookHandleResult result = service(r -> null).handle(request);

        assertThat(result.outcome()).isEqualTo(WebhookOutcome.FAILED);
        assertThat(result.message()).contains("no event");
        verifyNoInteractions(eventLogHelper, invoiceHelper, billingService, dunningService);
    }

    @Test
    @DisplayName("a parsed event whose provider does not match the request provider is refused")
    void handle_providerMismatch_refuses() {
        when(verifier.verify(any())).thenReturn(true);

        WebhookHandleResult result = service(r -> event("other-provider")).handle(request);

        assertThat(result.outcome()).isEqualTo(WebhookOutcome.REFUSED_UNKNOWN_EVENT);
        assertThat(result.eventId()).isEqualTo("evt_1");
        assertThat(result.message()).contains("provider");
        verifyNoInteractions(eventLogHelper, invoiceHelper, billingService, dunningService);
    }

    @Test
    @DisplayName("without a TenantDetailsLoader the tenant cannot be bound and the event fails")
    void handle_noTenantLoader_fails() {
        when(verifier.verify(any())).thenReturn(true);

        WebhookHandleResult result = service(r -> event("stripe")).handle(request);

        assertThat(result.outcome()).isEqualTo(WebhookOutcome.FAILED);
        assertThat(result.eventId()).isEqualTo("evt_1");
        assertThat(result.message()).contains("TenantDetailsLoader");
        verifyNoInteractions(eventLogHelper, invoiceHelper, billingService, dunningService);
    }
}

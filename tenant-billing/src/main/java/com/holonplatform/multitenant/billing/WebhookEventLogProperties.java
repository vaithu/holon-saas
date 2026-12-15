package com.holonplatform.multitenant.billing;

import com.holonplatform.core.Validator;
import com.holonplatform.core.property.PathProperty;
import com.holonplatform.core.property.StringProperty;
import com.holonplatform.core.property.TemporalProperty;
import com.holonplatform.multitenant.billing.webhook.PaymentWebhookEventType;

import java.time.Instant;

/**
 * Holon property model for {@link WebhookEventLog}. Enum-valued fields are
 * {@link PathProperty} of the enum type so typed filters and bulk updates bind the enum, not a
 * String Hibernate would reject against the {@code @Enumerated} field.
 */
public interface WebhookEventLogProperties {

    StringProperty EVENT_LOG_ID = StringProperty.create("eventLogId")
            .withValidator(Validator.notBlank());

    StringProperty PROVIDER_ID = StringProperty.create("providerId")
            .withValidator(Validator.notBlank());

    StringProperty EVENT_ID = StringProperty.create("eventId")
            .withValidator(Validator.notBlank());

    PathProperty<PaymentWebhookEventType> EVENT_TYPE =
            PathProperty.create("eventType", PaymentWebhookEventType.class)
                    .withValidator(Validator.notNull());

    StringProperty TENANT_ID = StringProperty.create("tenantId")
            .withValidator(Validator.notBlank());

    StringProperty RESOURCE_ID = StringProperty.create("resourceId");

    TemporalProperty<Instant> OCCURRED_AT = TemporalProperty.create("occurredAt", Instant.class);

    TemporalProperty<Instant> RECEIVED_AT = TemporalProperty.create("receivedAt", Instant.class);

    PathProperty<WebhookEventStatus> STATUS =
            PathProperty.create("status", WebhookEventStatus.class)
                    .withValidator(Validator.notNull());

    TemporalProperty<Instant> PROCESSED_AT = TemporalProperty.create("processedAt", Instant.class);
}

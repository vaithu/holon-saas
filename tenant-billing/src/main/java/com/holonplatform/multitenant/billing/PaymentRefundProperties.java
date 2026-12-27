package com.holonplatform.multitenant.billing;

import com.holonplatform.core.Validator;
import com.holonplatform.core.property.NumericProperty;
import com.holonplatform.core.property.PathProperty;
import com.holonplatform.core.property.StringProperty;
import com.holonplatform.core.property.TemporalProperty;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Holon property model for {@link PaymentRefund}.
 *
 * <p>The status column is declared as a {@link PathProperty} rather than a {@code StringProperty}:
 * the underlying field is an {@code @Enumerated(EnumType.STRING)} enum and Hibernate validates a
 * query argument against the field's Java type, so a String binding is rejected at runtime.
 */
public interface PaymentRefundProperties {

    StringProperty REFUND_ID = StringProperty.create("refundId")
            .withValidator(Validator.notBlank());

    StringProperty TENANT_ID = StringProperty.create("tenantId")
            .withValidator(Validator.notBlank());

    StringProperty INVOICE_ID = StringProperty.create("invoiceId")
            .withValidator(Validator.notBlank());

    NumericProperty<Integer> SEQUENCE = NumericProperty.create("sequence", Integer.class);

    StringProperty PROVIDER_CHARGE_REF = StringProperty.create("providerChargeRef");

    StringProperty PROVIDER_REFUND_REF = StringProperty.create("providerRefundRef");

    NumericProperty<BigDecimal> AMOUNT = NumericProperty.create("amount", BigDecimal.class);

    StringProperty CURRENCY = StringProperty.create("currency");

    PathProperty<PaymentRefundStatus> STATUS = PathProperty.create("status", PaymentRefundStatus.class);

    StringProperty REASON = StringProperty.create("reason");

    StringProperty FAILURE_CODE = StringProperty.create("failureCode");

    StringProperty MESSAGE = StringProperty.create("message");

    StringProperty IDEMPOTENCY_KEY = StringProperty.create("idempotencyKey")
            .withValidator(Validator.notBlank());

    TemporalProperty<Instant> REQUESTED_AT = TemporalProperty.create("requestedAt", Instant.class);

    TemporalProperty<Instant> PROCESSED_AT = TemporalProperty.create("processedAt", Instant.class);
}

package com.holonplatform.multitenant.billing;

import com.holonplatform.core.Validator;
import com.holonplatform.core.property.NumericProperty;
import com.holonplatform.core.property.PathProperty;
import com.holonplatform.core.property.StringProperty;
import com.holonplatform.core.property.TemporalProperty;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Holon {@link com.holonplatform.core.property.PropertySet} interface for {@link UsageRecord}.
 *
 * <p>Field names mirror the JavaBean accessor names on {@link UsageRecord}, which is what
 * Holon's {@code BeanDatastoreHelper} introspects. The enum-backed {@link #STATUS} is a
 * {@link PathProperty} of the enum type for the same reason {@link InvoiceProperties#STATUS}
 * is: Hibernate validates query arguments against the entity field's Java type.
 */
public interface UsageRecordProperties {

    StringProperty USAGE_ID = StringProperty.create("usageId")
            .withValidator(Validator.notBlank());

    StringProperty TENANT_ID = StringProperty.create("tenantId")
            .withValidator(Validator.notBlank());

    StringProperty METRIC = StringProperty.create("metric")
            .withValidator(Validator.notBlank());

    NumericProperty<BigDecimal> QUANTITY = NumericProperty.create("quantity", BigDecimal.class);

    TemporalProperty<Instant> OCCURRED_AT = TemporalProperty.create("occurredAt", Instant.class);

    TemporalProperty<Instant> RECORDED_AT = TemporalProperty.create("recordedAt", Instant.class);

    StringProperty IDEMPOTENCY_KEY = StringProperty.create("idempotencyKey");

    PathProperty<UsageRecordStatus> STATUS = PathProperty.create("status", UsageRecordStatus.class)
            .withValidator(Validator.notNull());

    StringProperty INVOICE_ID = StringProperty.create("invoiceId");
}

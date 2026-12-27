package com.holonplatform.multitenant.billing;

import com.holonplatform.core.Validator;
import com.holonplatform.core.property.NumericProperty;
import com.holonplatform.core.property.StringProperty;
import com.holonplatform.core.property.TemporalProperty;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Holon property model for {@link PaymentReceipt}.
 *
 * <p>No property is declared as a plain {@code String} against an enum field here, because a
 * receipt has no enum column; every field below maps one-to-one onto the entity's own field.
 */
public interface PaymentReceiptProperties {

    StringProperty RECEIPT_ID = StringProperty.create("receiptId")
            .withValidator(Validator.notBlank());

    StringProperty TENANT_ID = StringProperty.create("tenantId")
            .withValidator(Validator.notBlank());

    StringProperty INVOICE_ID = StringProperty.create("invoiceId")
            .withValidator(Validator.notBlank());

    NumericProperty<BigDecimal> AMOUNT = NumericProperty.create("amount", BigDecimal.class);

    StringProperty CURRENCY = StringProperty.create("currency");

    TemporalProperty<Instant> PAID_AT = TemporalProperty.create("paidAt", Instant.class);

    TemporalProperty<Instant> ISSUED_AT = TemporalProperty.create("issuedAt", Instant.class);

    StringProperty PROVIDER_ID = StringProperty.create("providerId");

    StringProperty PROVIDER_CHARGE_REF = StringProperty.create("providerChargeRef");

    StringProperty DESCRIPTION = StringProperty.create("description");
}

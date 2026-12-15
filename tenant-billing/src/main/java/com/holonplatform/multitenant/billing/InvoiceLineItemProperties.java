package com.holonplatform.multitenant.billing;

import com.holonplatform.core.Validator;
import com.holonplatform.core.property.NumericProperty;
import com.holonplatform.core.property.StringProperty;
import com.holonplatform.core.property.TemporalProperty;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Holon property model for {@link InvoiceLineItem}.
 */
public interface InvoiceLineItemProperties {

    StringProperty LINE_ITEM_ID = StringProperty.create("lineItemId")
            .withValidator(Validator.notBlank());

    StringProperty INVOICE_ID = StringProperty.create("invoiceId")
            .withValidator(Validator.notBlank());

    StringProperty TENANT_ID = StringProperty.create("tenantId")
            .withValidator(Validator.notBlank());

    NumericProperty<Integer> LINE_NUMBER = NumericProperty.create("lineNumber", Integer.class);

    StringProperty DESCRIPTION = StringProperty.create("description");

    StringProperty METRIC = StringProperty.create("metric");

    NumericProperty<BigDecimal> QUANTITY = NumericProperty.create("quantity", BigDecimal.class);

    NumericProperty<BigDecimal> UNIT_PRICE = NumericProperty.create("unitPrice", BigDecimal.class);

    NumericProperty<BigDecimal> AMOUNT = NumericProperty.create("amount", BigDecimal.class);

    NumericProperty<BigDecimal> TAX_AMOUNT = NumericProperty.create("taxAmount", BigDecimal.class);

    StringProperty CURRENCY = StringProperty.create("currency");

    TemporalProperty<Instant> CREATED_AT = TemporalProperty.create("createdAt", Instant.class);
}

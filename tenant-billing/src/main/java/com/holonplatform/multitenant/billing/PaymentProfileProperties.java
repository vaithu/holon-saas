package com.holonplatform.multitenant.billing;

import com.holonplatform.core.Validator;
import com.holonplatform.core.property.NumericProperty;
import com.holonplatform.core.property.PathProperty;
import com.holonplatform.core.property.StringProperty;
import com.holonplatform.core.property.TemporalProperty;
import com.holonplatform.multitenant.billing.payment.PaymentMethodType;

import java.time.Instant;

/**
 * Holon property model for {@link PaymentProfile}.
 */
public interface PaymentProfileProperties {

    StringProperty TENANT_ID = StringProperty.create("tenantId")
            .withValidator(Validator.notBlank());

    StringProperty PROVIDER_ID = StringProperty.create("providerId")
            .withValidator(Validator.notBlank());

    StringProperty CUSTOMER_REF = StringProperty.create("customerRef")
            .withValidator(Validator.notBlank());

    StringProperty PAYMENT_METHOD_REF = StringProperty.create("paymentMethodRef");

    PathProperty<PaymentMethodType> METHOD_TYPE =
            PathProperty.create("methodType", PaymentMethodType.class);

    StringProperty LAST4 = StringProperty.create("last4");

    NumericProperty<Integer> EXP_MONTH = NumericProperty.create("expMonth", Integer.class);

    NumericProperty<Integer> EXP_YEAR = NumericProperty.create("expYear", Integer.class);

    TemporalProperty<Instant> UPDATED_AT = TemporalProperty.create("updatedAt", Instant.class);
}

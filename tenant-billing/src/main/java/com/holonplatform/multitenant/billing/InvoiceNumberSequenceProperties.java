package com.holonplatform.multitenant.billing;

import com.holonplatform.core.Validator;
import com.holonplatform.core.property.NumericProperty;
import com.holonplatform.core.property.StringProperty;
import com.holonplatform.core.property.TemporalProperty;

import java.time.Instant;

/**
 * Holon property model for {@link InvoiceNumberSequence}.
 */
public interface InvoiceNumberSequenceProperties {

    StringProperty SEQUENCE_KEY = StringProperty.create("sequenceKey")
            .withValidator(Validator.notBlank());

    NumericProperty<Long> CURRENT_VALUE = NumericProperty.create("currentValue", Long.class);

    TemporalProperty<Instant> UPDATED_AT = TemporalProperty.create("updatedAt", Instant.class);
}

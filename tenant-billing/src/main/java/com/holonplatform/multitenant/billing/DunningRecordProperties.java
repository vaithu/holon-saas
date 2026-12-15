package com.holonplatform.multitenant.billing;

import com.holonplatform.core.Validator;
import com.holonplatform.core.property.NumericProperty;
import com.holonplatform.core.property.PathProperty;
import com.holonplatform.core.property.StringProperty;
import com.holonplatform.core.property.TemporalProperty;
import com.holonplatform.multitenant.billing.dunning.DunningState;

import java.time.Instant;

/**
 * Holon property model for {@link DunningRecord}. {@link #STATE} is a typed
 * {@link PathProperty} because the entity field is an {@code @Enumerated} enum.
 */
public interface DunningRecordProperties {

    StringProperty TENANT_ID = StringProperty.create("tenantId")
            .withValidator(Validator.notBlank());

    StringProperty INVOICE_ID = StringProperty.create("invoiceId");

    PathProperty<DunningState> STATE = PathProperty.create("state", DunningState.class)
            .withValidator(Validator.notNull());

    NumericProperty<Integer> ATTEMPTS = NumericProperty.create("attempts", Integer.class);

    TemporalProperty<Instant> NEXT_ACTION_AT = TemporalProperty.create("nextActionAt", Instant.class);

    TemporalProperty<Instant> GRACE_ENDS_AT = TemporalProperty.create("graceEndsAt", Instant.class);

    TemporalProperty<Instant> STARTED_AT = TemporalProperty.create("startedAt", Instant.class);

    TemporalProperty<Instant> UPDATED_AT = TemporalProperty.create("updatedAt", Instant.class);

    TemporalProperty<Instant> SUSPENDED_AT = TemporalProperty.create("suspendedAt", Instant.class);

    TemporalProperty<Instant> RESOLVED_AT = TemporalProperty.create("resolvedAt", Instant.class);

    StringProperty LAST_FAILURE_REASON = StringProperty.create("lastFailureReason");
}

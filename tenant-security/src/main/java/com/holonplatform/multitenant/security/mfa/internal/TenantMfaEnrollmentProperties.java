package com.holonplatform.multitenant.security.mfa.internal;

import com.holonplatform.core.property.NumericProperty;
import com.holonplatform.core.property.StringProperty;
import com.holonplatform.core.property.TemporalProperty;

import java.time.Instant;

/**
 * Holon {@code PropertySet} for {@link TenantMfaEnrollmentEntity}.
 */
public interface TenantMfaEnrollmentProperties {

    NumericProperty<Long> ID = NumericProperty.create("id", Long.class);
    StringProperty TENANT_ID = StringProperty.create("tenantId");
    StringProperty USER_ID = StringProperty.create("userId");
    StringProperty SECRET = StringProperty.create("secret");
    TemporalProperty<Instant> CREATED_AT = TemporalProperty.create("createdAt", Instant.class);
    TemporalProperty<Instant> CONFIRMED_AT = TemporalProperty.create("confirmedAt", Instant.class);
}

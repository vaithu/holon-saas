package com.holonplatform.multitenant.security.mfa.internal;

import com.holonplatform.core.property.NumericProperty;
import com.holonplatform.core.property.StringProperty;
import com.holonplatform.core.property.TemporalProperty;

import java.time.Instant;

/**
 * Holon {@code PropertySet} for {@link TenantMfaBackupCodeEntity}.
 */
public interface TenantMfaBackupCodeProperties {

    NumericProperty<Long> ID = NumericProperty.create("id", Long.class);
    StringProperty TENANT_ID = StringProperty.create("tenantId");
    StringProperty USER_ID = StringProperty.create("userId");
    StringProperty CODE_HASH = StringProperty.create("codeHash");
    TemporalProperty<Instant> CREATED_AT = TemporalProperty.create("createdAt", Instant.class);
    TemporalProperty<Instant> USED_AT = TemporalProperty.create("usedAt", Instant.class);
}

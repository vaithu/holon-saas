package com.holonplatform.multitenant.security.session.internal;

import com.holonplatform.core.property.NumericProperty;
import com.holonplatform.core.property.StringProperty;
import com.holonplatform.core.property.TemporalProperty;

import java.time.Instant;

/**
 * Holon {@code PropertySet} for {@link TenantSessionEntity}.
 *
 * <p>Temporal properties are typed; bulk updates must bind them via the typed
 * {@code set(Property, value)} overload rather than by name.
 */
public interface TenantSessionProperties {

    NumericProperty<Long> ID = NumericProperty.create("id", Long.class);

    StringProperty SESSION_ID = StringProperty.create("sessionId");

    StringProperty TENANT_ID = StringProperty.create("tenantId");

    StringProperty USER_ID = StringProperty.create("userId");

    TemporalProperty<Instant> CREATED_AT = TemporalProperty.create("createdAt", Instant.class);

    TemporalProperty<Instant> LAST_ACCESSED_AT = TemporalProperty.create("lastAccessedAt", Instant.class);

    TemporalProperty<Instant> EXPIRES_AT = TemporalProperty.create("expiresAt", Instant.class);

    TemporalProperty<Instant> REVOKED_AT = TemporalProperty.create("revokedAt", Instant.class);

    StringProperty IP_ADDRESS = StringProperty.create("ipAddress");

    StringProperty USER_AGENT = StringProperty.create("userAgent");
}

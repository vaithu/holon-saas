package com.holonplatform.multitenant.security.idp;

import com.holonplatform.core.property.NumericProperty;
import com.holonplatform.core.property.PathProperty;
import com.holonplatform.core.property.StringProperty;
import com.holonplatform.core.property.TemporalProperty;

import java.time.Instant;

/**
 * Holon {@code PropertySet} for {@link TenantIdentityProvider}.
 *
 * <p>{@link #TYPE} is a {@code PathProperty<IdentityProviderType>} because the column is
 * {@code @Enumerated(EnumType.STRING)}.
 */
public interface TenantIdentityProviderProperties {

    NumericProperty<Long> ID = NumericProperty.create("id", Long.class);
    StringProperty TENANT_ID = StringProperty.create("tenantId");
    StringProperty PROVIDER_ID = StringProperty.create("providerId");
    PathProperty<IdentityProviderType> TYPE =
            PathProperty.create("type", IdentityProviderType.class);
    StringProperty DISPLAY_NAME = StringProperty.create("displayName");
    StringProperty ISSUER_URL = StringProperty.create("issuerUrl");
    StringProperty CLIENT_ID = StringProperty.create("clientId");
    StringProperty CLIENT_SECRET_REFERENCE = StringProperty.create("clientSecretReference");
    StringProperty METADATA_URL = StringProperty.create("metadataUrl");
    StringProperty SCOPES = StringProperty.create("scopes");
    TemporalProperty<Instant> CREATED_AT = TemporalProperty.create("createdAt", Instant.class);
    TemporalProperty<Instant> UPDATED_AT = TemporalProperty.create("updatedAt", Instant.class);
}

package com.holonplatform.multitenant.security.apikey;

import com.holonplatform.core.Validator;
import com.holonplatform.core.property.NumericProperty;
import com.holonplatform.core.property.StringProperty;
import com.holonplatform.core.property.TemporalProperty;

import java.time.Instant;

/**
 * Holon {@code PropertySet} for {@link TenantApiKey}.
 *
 * <p>Typed properties (rather than raw property-name strings) are required for bulk updates:
 * Hibernate validates the bound argument against the mapped field's Java type, and a by-name
 * update binds a String even for temporal columns. The id field is a generated identity, so the
 * {@code id} property name matches the explicit {@code @Column(name = "id")} mapping.
 */
public interface TenantApiKeyProperties {

    NumericProperty<Long> ID = NumericProperty.create("id", Long.class);

    StringProperty TENANT_ID = StringProperty.create("tenantId")
            .withValidator(Validator.notBlank());

    StringProperty PREFIX = StringProperty.create("prefix")
            .withValidator(Validator.notBlank());

    StringProperty SERVICE_ACCOUNT = StringProperty.create("serviceAccount");

    StringProperty NAME = StringProperty.create("name")
            .withValidator(Validator.notBlank());

    StringProperty SECRET_HASH = StringProperty.create("secretHash")
            .withValidator(Validator.notBlank());

    StringProperty SCOPES = StringProperty.create("scopes");

    TemporalProperty<Instant> CREATED_AT = TemporalProperty.create("createdAt", Instant.class);

    StringProperty CREATED_BY = StringProperty.create("createdBy");

    TemporalProperty<Instant> EXPIRES_AT = TemporalProperty.create("expiresAt", Instant.class);

    TemporalProperty<Instant> REVOKED_AT = TemporalProperty.create("revokedAt", Instant.class);

    TemporalProperty<Instant> LAST_USED_AT = TemporalProperty.create("lastUsedAt", Instant.class);
}

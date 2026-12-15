package com.holonplatform.multitenant.users;

import com.holonplatform.core.Validator;
import com.holonplatform.core.property.PropertySet;
import com.holonplatform.core.property.StringProperty;
import com.holonplatform.core.property.TemporalProperty;

import java.time.Instant;

/**
 * Holon {@link PropertySet} for {@link EmailVerificationToken}, used by the tenant-aware
 * Datastore helper for type-safe queries.
 */
public interface EmailVerificationTokenProperties {

    StringProperty TOKEN_HASH = StringProperty.create("tokenHash")
            .messageCode("email_verification.token_hash")
            .withValidator(Validator.notBlank());

    StringProperty TENANT_ID = StringProperty.create("tenantId")
            .messageCode("email_verification.tenant_id")
            .withValidator(Validator.notBlank());

    StringProperty EMAIL = StringProperty.create("email")
            .messageCode("email_verification.email")
            .withValidator(Validator.notBlank());

    TemporalProperty<Instant> CREATED_AT = TemporalProperty.instant("createdAt")
            .messageCode("email_verification.created_at");

    TemporalProperty<Instant> EXPIRES_AT = TemporalProperty.instant("expiresAt")
            .messageCode("email_verification.expires_at");

    TemporalProperty<Instant> USED_AT = TemporalProperty.instant("usedAt")
            .messageCode("email_verification.used_at");

    TemporalProperty<Instant> INVALIDATED_AT = TemporalProperty.instant("invalidatedAt")
            .messageCode("email_verification.invalidated_at");
}

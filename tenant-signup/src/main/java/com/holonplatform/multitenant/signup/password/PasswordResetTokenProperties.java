package com.holonplatform.multitenant.signup.password;

import com.holonplatform.core.Validator;
import com.holonplatform.core.property.PropertySet;
import com.holonplatform.core.property.StringProperty;
import com.holonplatform.core.property.TemporalProperty;

import java.time.Instant;

/**
 * Holon {@link PropertySet} for {@link PasswordResetToken}, used by the tenant-aware
 * Datastore helper for type-safe queries/bulk updates.
 */
public interface PasswordResetTokenProperties {

    StringProperty TOKEN_HASH = StringProperty.create("tokenHash")
            .messageCode("password_reset.token_hash")
            .withValidator(Validator.notBlank());

    StringProperty TENANT_ID = StringProperty.create("tenantId")
            .messageCode("password_reset.tenant_id")
            .withValidator(Validator.notBlank());

    StringProperty EMAIL = StringProperty.create("email")
            .messageCode("password_reset.email")
            .withValidator(Validator.notBlank());

    TemporalProperty<Instant> CREATED_AT = TemporalProperty.instant("createdAt")
            .messageCode("password_reset.created_at");

    TemporalProperty<Instant> EXPIRES_AT = TemporalProperty.instant("expiresAt")
            .messageCode("password_reset.expires_at");

    TemporalProperty<Instant> USED_AT = TemporalProperty.instant("usedAt")
            .messageCode("password_reset.used_at");

    TemporalProperty<Instant> INVALIDATED_AT = TemporalProperty.instant("invalidatedAt")
            .messageCode("password_reset.invalidated_at");
}

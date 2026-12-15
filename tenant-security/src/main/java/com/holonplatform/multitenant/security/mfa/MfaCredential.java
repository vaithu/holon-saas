package com.holonplatform.multitenant.security.mfa;

import java.time.Instant;
import java.util.Objects;

/**
 * Stored MFA enrolment for one user in one tenant.
 *
 * <p>The TOTP {@link #secret()} is kept in the store so verification can compute codes. It is
 * never returned from the service API (enrolment returns it exactly once) and must never be
 * logged. Applications that need encryption at rest should protect the underlying column/table
 * (or provide their own {@link TenantMfaStore}).
 *
 * @param tenantId    tenant identifier
 * @param userId      user identifier / principal name
 * @param secret      Base32 TOTP secret
 * @param confirmed   whether the user has proven possession with a valid code
 * @param enabled     administrative enable flag (independent of confirmation)
 * @param createdAt   enrolment creation time
 * @param confirmedAt confirmation time, or null
 */
public record MfaCredential(String tenantId, String userId, String secret, boolean confirmed,
                            boolean enabled, Instant createdAt, Instant confirmedAt) {

    public MfaCredential {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(secret, "secret must not be null");
        Objects.requireNonNull(createdAt, "createdAt must not be null");
    }

    /** Active credentials are both confirmed and enabled. */
    public boolean isActive() {
        return confirmed && enabled;
    }

    public MfaCredential withConfirmed(Instant at) {
        return new MfaCredential(tenantId, userId, secret, true, enabled, createdAt, at);
    }

    public MfaCredential withEnabled(boolean newEnabled) {
        return new MfaCredential(tenantId, userId, secret, confirmed, newEnabled, createdAt, confirmedAt);
    }
}

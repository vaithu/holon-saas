package com.holonplatform.multitenant.security.audit;

/**
 * Actions emitted by the identity-platform security components (API keys, sessions, MFA,
 * per-tenant identity providers).
 *
 * <p>This module's audit vocabulary is deliberately independent of
 * {@code com.holonplatform.multitenant.audit.AuditAction} so that the security module does not
 * require the audit module on the runtime classpath; the optional audit bridge maps these values
 * onto the tenant audit vocabulary.
 */
public enum IdentityAuditAction {

    API_KEY_CREATED,
    API_KEY_ROTATED,
    API_KEY_REVOKED,
    SESSION_REVOKED,
    SESSION_REVOKED_FOR_USER,
    SESSION_REVOKED_FOR_TENANT,
    MFA_ENROLLED,
    MFA_CONFIRMED,
    MFA_DISABLED,
    MFA_REQUIREMENT_CHANGED,
    IDENTITY_PROVIDER_CONFIGURED,
    IDENTITY_PROVIDER_REMOVED
}

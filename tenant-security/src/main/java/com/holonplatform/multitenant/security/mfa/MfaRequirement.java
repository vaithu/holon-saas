package com.holonplatform.multitenant.security.mfa;

/**
 * Per-tenant MFA policy.
 *
 * <p>Stored as an enum-backed column and therefore exposed as a typed
 * {@code PathProperty<MfaRequirement>} in the property model — a String binding would be
 * rejected by Hibernate when filtering or updating this field.
 */
public enum MfaRequirement {

    /** MFA is not required; users may still enrol voluntarily. */
    DISABLED,

    /** Users may enrol and step-up APIs accept verification, but ordinary login is unaffected. */
    OPTIONAL,

    /** Tenant policy requires MFA; callers should check {@code isMfaRequired(tenantId)}. */
    REQUIRED
}

package com.holonplatform.multitenant.security.idp;

/**
 * Supported external identity-provider protocol families.
 *
 * <p>This is an extension point only: the framework models and persists the configuration and
 * enforces the tenant's {@code SSO} feature flag. It deliberately does not implement an
 * OIDC/SAML client; applications plug their own client into these stored settings.
 */
public enum IdentityProviderType {
    OIDC,
    SAML,
    CUSTOM
}

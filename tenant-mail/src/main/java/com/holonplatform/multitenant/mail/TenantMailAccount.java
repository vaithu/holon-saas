package com.holonplatform.multitenant.mail;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The mailbox configuration of a single tenant.
 *
 * <p>This is the provider-neutral shape the bridge needs in order to build a mail provider for a
 * tenant. {@link #credentialsLocation()} is a Spring resource URL for the Gmail service account
 * key; other providers can carry whatever they need in {@link #attributes()} rather than forcing a
 * new field onto every tenant.
 *
 * <p><strong>Never log an instance of this class.</strong> {@link #toString()} is deliberately
 * redacted, because the credentials location frequently embeds a secret path.
 *
 * @param accountId           the mailbox identifier, normally its e-mail address (not null)
 * @param credentialsLocation Spring resource URL of the provider credentials, may be {@code null}
 *                            when the provider is configured some other way
 * @param delegatedUser       the mailbox impersonated via domain-wide delegation, may be
 *                            {@code null}
 * @param attributes          additional provider-specific settings, never {@code null}
 */
public record TenantMailAccount(
        String accountId,
        String credentialsLocation,
        String delegatedUser,
        Map<String, String> attributes) {

    public TenantMailAccount {
        Objects.requireNonNull(accountId, "accountId must not be null");
        if (accountId.isBlank()) {
            throw new IllegalArgumentException("accountId must not be blank");
        }
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
    }

    /**
     * Creates an account from the mailbox address and a credentials location, impersonating the
     * same address.
     *
     * @param accountId           the mailbox address (not null)
     * @param credentialsLocation the credentials resource URL
     * @return a new account
     */
    public static TenantMailAccount of(String accountId, String credentialsLocation) {
        return new TenantMailAccount(accountId, credentialsLocation, accountId, Map.of());
    }

    /**
     * @return an {@link Optional} wrapping the credentials location
     */
    public Optional<String> findCredentialsLocation() {
        return Optional.ofNullable(credentialsLocation);
    }

    /**
     * @return the impersonated mailbox, falling back to {@link #accountId()}
     */
    public String resolveDelegatedUser() {
        return delegatedUser == null || delegatedUser.isBlank() ? accountId : delegatedUser;
    }

    /**
     * @param name the attribute name
     * @return an {@link Optional} wrapping the attribute value
     */
    public Optional<String> attribute(String name) {
        return Optional.ofNullable(attributes.get(name));
    }

    @Override
    public String toString() {
        // Redacted on purpose: the credentials location often embeds a secret path.
        return "TenantMailAccount[accountId=" + accountId + ", credentials=<redacted>]";
    }
}

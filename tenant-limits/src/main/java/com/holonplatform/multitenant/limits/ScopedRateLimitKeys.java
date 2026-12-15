package com.holonplatform.multitenant.limits;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Encodes a {@link RateLimitScope} subject into the key handed to a {@link TenantRateLimiter}.
 *
 * <p>{@link TenantRateLimiter} is addressed by {@code (tenantId, key)}. Per-user and per-IP
 * limits are therefore expressed as a <em>scoped key</em>: {@code "<baseKey>#<scope>:<subject>"}
 * — for example {@code api.requests#user:alice}. The separator {@code '#'} cannot occur in the
 * dot-notation keys the framework defines ({@link TenantLimitKeys}), so a scoped key is
 * unambiguous and the base key (which carries the {@link TenantRateLimiter.LimitDefinition})
 * can be recovered from it.
 *
 * <p>Limit definitions stay registered on the <em>base</em> key: an application registers
 * {@code api.requests} once and gets a per-user bucket for every user without registering
 * anything per user. Both shipped limiters resolve a definition through
 * {@link #baseKey(String)} for that reason.
 *
 * @since 1.1.0
 */
public final class ScopedRateLimitKeys {

    /** Separator between the base key and the scope/subject suffix. */
    public static final char SEPARATOR = '#';

    private ScopedRateLimitKeys() {}

    /**
     * Builds the key a limiter is called with for the given scope and subject.
     *
     * <p>Returns {@code baseKey} unchanged for {@link RateLimitScope#TENANT} or a blank subject:
     * an unresolvable subject falls back to the tenant bucket rather than to a shared,
     * cross-tenant or per-empty-string bucket, and never to "unlimited".
     *
     * @param baseKey the configured key; must not be null
     * @param scope   the scope; null is treated as {@link RateLimitScope#TENANT}
     * @param subject the user id or IP address; may be null/blank
     * @return the key to pass to the limiter; never null
     */
    public static String compose(String baseKey, RateLimitScope scope, String subject) {
        Objects.requireNonNull(baseKey, "baseKey must not be null");
        if (scope == null || scope == RateLimitScope.TENANT || subject == null || subject.isBlank()) {
            return baseKey;
        }
        return baseKey + SEPARATOR + scope.name().toLowerCase(Locale.ROOT) + ':' + subject;
    }

    /**
     * Extracts the base key (the one a {@link TenantRateLimiter.LimitDefinition} is registered
     * under) from a possibly scoped key.
     *
     * @param key a key passed to the limiter; may be null
     * @return the base key, or the argument unchanged when it is not scoped
     */
    public static String baseKey(String key) {
        if (key == null) {
            return null;
        }
        int index = key.indexOf(SEPARATOR);
        return index > 0 ? key.substring(0, index) : key;
    }

    /**
     * Returns the scope encoded in a key, if any.
     *
     * @param key a key passed to the limiter
     * @return the scope, or empty when the key is not scoped
     */
    public static Optional<RateLimitScope> scopeOf(String key) {
        if (key == null) {
            return Optional.empty();
        }
        int index = key.indexOf(SEPARATOR);
        if (index <= 0 || index == key.length() - 1) {
            return Optional.empty();
        }
        String suffix = key.substring(index + 1);
        int colon = suffix.indexOf(':');
        String name = colon >= 0 ? suffix.substring(0, colon) : suffix;
        try {
            return Optional.of(RateLimitScope.valueOf(name.toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /**
     * Returns the subject encoded in a key (the user id or IP), if any.
     *
     * @param key a key passed to the limiter
     * @return the subject, or empty when the key is not scoped
     */
    public static Optional<String> subjectOf(String key) {
        if (key == null) {
            return Optional.empty();
        }
        int index = key.indexOf(SEPARATOR);
        if (index <= 0) {
            return Optional.empty();
        }
        String suffix = key.substring(index + 1);
        int colon = suffix.indexOf(':');
        if (colon < 0 || colon == suffix.length() - 1) {
            return Optional.empty();
        }
        return Optional.of(suffix.substring(colon + 1));
    }
}

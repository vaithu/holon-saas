package com.holonplatform.multitenant.security.apikey;

import java.util.Objects;

/**
 * Result of creating or rotating an API key.
 *
 * <p>{@link #token()} is the only time the raw secret is available — the service stores only its
 * hash. Callers must show it to the user once and never persist or log it.
 *
 * @param apiKey the stored key metadata (contains the visible prefix, never the raw secret)
 * @param token  the full raw token to hand to the client
 */
public record ApiKeyCreated(TenantApiKey apiKey, String token) {

    public ApiKeyCreated {
        Objects.requireNonNull(apiKey, "apiKey must not be null");
        Objects.requireNonNull(token, "token must not be null");
    }

    public String prefix() {
        return apiKey.getPrefix();
    }
}

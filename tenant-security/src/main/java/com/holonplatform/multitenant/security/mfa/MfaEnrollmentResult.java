package com.holonplatform.multitenant.security.mfa;

import java.util.List;
import java.util.Objects;

/**
 * Result of starting TOTP enrolment.
 *
 * <p>The {@link #secret()} and {@link #backupCodes()} are shown to the user exactly once; the
 * store keeps only the secret (needed to verify codes) and hashes of the backup codes.
 *
 * @param secret      Base32 TOTP secret
 * @param otpauthUri  provisioning URI for authenticator apps
 * @param backupCodes one-time recovery codes (plaintext, shown once)
 */
public record MfaEnrollmentResult(String secret, String otpauthUri, List<String> backupCodes) {

    public MfaEnrollmentResult {
        Objects.requireNonNull(secret, "secret must not be null");
        Objects.requireNonNull(otpauthUri, "otpauthUri must not be null");
        backupCodes = List.copyOf(backupCodes != null ? backupCodes : List.of());
    }
}

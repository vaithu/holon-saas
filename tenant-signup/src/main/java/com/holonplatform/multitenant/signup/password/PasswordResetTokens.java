package com.holonplatform.multitenant.signup.password;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Utilities for password-reset tokens.
 *
 * <p>Deliberately identical in construction to
 * {@code com.holonplatform.multitenant.invitations.InvitationTokens}: the raw token is a random
 * UUID returned once to the caller (and passed to the sender), while only its SHA-256 hex digest
 * is persisted as the primary key. A database read, backup or log line therefore cannot be
 * replayed as a live reset token.
 *
 * <p>This small utility is intentionally duplicated rather than imported from
 * {@code tenant-invitations}: that module depends on {@code tenant-users}, and adding a
 * dependency in the other direction (or dragging the invitation auto-configuration into every
 * signup consumer) would be worse than repeating twenty lines with the exact same algorithm.
 */
public final class PasswordResetTokens {

    private PasswordResetTokens() {
    }

    /** Generates a new cryptographically random raw reset token. */
    public static String generateRawToken() {
        return UUID.randomUUID().toString();
    }

    /**
     * Returns the SHA-256 hex digest of the raw token, which is the value persisted as the token
     * primary key. Never log either value.
     */
    public static String hash(String rawToken) {
        if (rawToken == null) {
            throw new NullPointerException("rawToken must not be null");
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(rawToken.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashed);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available in this JVM", e);
        }
    }

    /** Constant-time comparison of a raw token against a stored hash. */
    public static boolean matches(String rawToken, String storedHash) {
        if (rawToken == null || storedHash == null) {
            return false;
        }
        return MessageDigest.isEqual(
                hash(rawToken).getBytes(StandardCharsets.UTF_8),
                storedHash.getBytes(StandardCharsets.UTF_8));
    }
}

package com.holonplatform.multitenant.users;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Utilities for email-verification tokens.
 *
 * <p>Follows the same scheme as
 * {@code com.holonplatform.multitenant.invitations.InvitationTokens}: the raw token is a random
 * UUID returned once to the caller (and passed to the sender), while only its SHA-256 hex digest
 * is stored as the primary key. A database read, backup or log line therefore cannot be replayed
 * as a live verification token.
 *
 * <p>The algorithm is duplicated rather than imported: {@code tenant-invitations} depends on
 * {@code tenant-users}, so this module cannot depend back on it.
 */
public final class EmailVerificationTokens {

    private EmailVerificationTokens() {
    }

    /** Generates a new cryptographically random raw verification token. */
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

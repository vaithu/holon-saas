package com.holonplatform.multitenant.invitations;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Utilities for invitation tokens.
 *
 * <p>The raw token is a random UUID returned only to the inviter (and embedded in the accept
 * link). The database stores only its SHA-256 hex digest as the primary key, so a database read,
 * backup or log line cannot be replayed as a live invitation token.
 */
public final class InvitationTokens {

    private InvitationTokens() {
    }

    /** Generates a new cryptographically random raw invitation token. */
    public static String generateRawToken() {
        return UUID.randomUUID().toString();
    }

    /**
     * Returns the SHA-256 hex digest of the raw token, which is the value persisted as the
     * invitation primary key.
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

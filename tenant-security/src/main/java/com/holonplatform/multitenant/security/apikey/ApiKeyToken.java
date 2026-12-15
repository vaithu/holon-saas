package com.holonplatform.multitenant.security.apikey;

import com.holonplatform.multitenant.TenantIdentifiers;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Formats, parses and hashes tenant API key tokens.
 *
 * <h2>Token format</h2>
 * <p>A token has the shape {@code hsk_<8 random chars>.<tenantId>.<secret>}. The first segment is
 * the <em>visible prefix</em>: it is stored in clear so an operator and the audit log can identify
 * a key, and it is what a client sees in a key listing. The secret is 32 cryptographically random
 * bytes (base64url, unpadded) and is <strong>never stored</strong> — only its SHA-256 hash is
 * persisted. The tenant id is carried in the token so a machine client needs no subdomain or
 * {@code X-Tenant-Id} header: the authentication filter can look the key up in the right tenant
 * schema and bind the tenant context before any tenant-scoped code runs.
 *
 * <h2>Why SHA-256 rather than bcrypt/argon2</h2>
 * <p>A 256-bit random secret has no low-entropy guess space, so a fast hash is appropriate and
 * avoids making every API request pay a password-hashing cost. Comparison is constant-time via
 * {@link MessageDigest#isEqual(byte[], byte[])}. (Passwords are a different problem and remain
 * behind A1's credential store.)
 */
public final class ApiKeyToken {

    /** Marker that starts every visible prefix. */
    public static final String PREFIX_MARKER = "hsk_";

    /** Number of random characters after the marker in a visible prefix. */
    public static final int PREFIX_RANDOM_LENGTH = 8;

    /** Number of random bytes in a key secret (256 bits). */
    public static final int SECRET_BYTES = 32;

    private static final String PREFIX_ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    private static final Pattern PREFIX_PATTERN =
            Pattern.compile("^hsk_[A-Za-z0-9]{" + PREFIX_RANDOM_LENGTH + "}$");

    private static final SecureRandom RANDOM = new SecureRandom();

    private ApiKeyToken() {
    }

    /** Generates a new random visible prefix, e.g. {@code hsk_9fK2xQ7a}. */
    public static String newVisiblePrefix() {
        StringBuilder sb = new StringBuilder(PREFIX_MARKER.length() + PREFIX_RANDOM_LENGTH);
        sb.append(PREFIX_MARKER);
        for (int i = 0; i < PREFIX_RANDOM_LENGTH; i++) {
            sb.append(PREFIX_ALPHABET.charAt(RANDOM.nextInt(PREFIX_ALPHABET.length())));
        }
        return sb.toString();
    }

    /** Generates a new random API key secret, base64url-encoded without padding. */
    public static String newSecret() {
        byte[] bytes = new byte[SECRET_BYTES];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * Formats the full token handed to the client exactly once at creation/rotation time.
     */
    public static String format(String tenantId, String prefix, String secret) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(prefix, "prefix must not be null");
        Objects.requireNonNull(secret, "secret must not be null");
        return prefix + "." + tenantId + "." + secret;
    }

    /**
     * Parses a raw token. Returns {@link Optional#empty()} for any malformed value — callers must
     * treat that as an authentication failure (fail closed), never as "no key supplied".
     */
    public static Optional<Parsed> parse(String token) {
        if (token == null) {
            return Optional.empty();
        }
        String normalized = token.trim();
        if (normalized.isEmpty()) {
            return Optional.empty();
        }
        String[] parts = normalized.split("\\.", -1);
        if (parts.length != 3) {
            return Optional.empty();
        }
        String prefix = parts[0];
        String tenantId = parts[1];
        String secret = parts[2];
        if (!PREFIX_PATTERN.matcher(prefix).matches()) {
            return Optional.empty();
        }
        if (!TenantIdentifiers.isValid(tenantId)) {
            return Optional.empty();
        }
        if (secret.length() < 20) {
            return Optional.empty();
        }
        return Optional.of(new Parsed(tenantId, prefix, secret));
    }

    /**
     * Returns the hex-encoded SHA-256 hash of a secret. This is the value persisted as
     * {@code secret_hash}; the raw secret is never stored.
     */
    public static String hashSecret(String secret) {
        Objects.requireNonNull(secret, "secret must not be null");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(secret.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every Java runtime", e);
        }
    }

    /**
     * Constant-time comparison of a candidate secret against a stored hash.
     *
     * @return {@code true} only when the hash of {@code candidateSecret} matches
     *         {@code expectedHash}; any null input returns {@code false}
     */
    public static boolean secretMatches(String candidateSecret, String expectedHash) {
        if (candidateSecret == null || expectedHash == null || expectedHash.isBlank()) {
            return false;
        }
        byte[] actual = hashSecret(candidateSecret).getBytes(StandardCharsets.UTF_8);
        byte[] expected = expectedHash.trim().toLowerCase().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(actual, expected);
    }

    /** The three components of a parsed API key token. */
    public record Parsed(String tenantId, String prefix, String secret) {

        public Parsed {
            Objects.requireNonNull(tenantId, "tenantId must not be null");
            Objects.requireNonNull(prefix, "prefix must not be null");
            Objects.requireNonNull(secret, "secret must not be null");
        }
    }
}

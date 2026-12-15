package com.holonplatform.multitenant.security.mfa;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;

/**
 * RFC 6238 TOTP (and RFC 4226 HOTP) implementation using only the JDK's HMAC-SHA1.
 *
 * <h2>Test vectors</h2>
 * <p>The RFC 6238 Appendix B SHA-1 vectors use the ASCII secret {@code "12345678901234567890"}
 * (base32 {@code GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ}) and 8 digits. Callers (including this module's
 * tests) can generate/verify with any digit count via the {@code digits} parameter.
 *
 * <h2>Why no external library</h2>
 * <p>TOTP is a small, stable algorithm and the framework avoids adding a dependency for it;
 * correctness is pinned by the RFC test vectors in {@code TotpTest}.
 *
 * <h2>Limits</h2>
 * <p>Verification checks a drift window of {@code 2 * allowedDriftSteps + 1} codes in
 * constant-time comparison. It does not prevent replay of a code within its time step — callers
 * that need replay protection must track the last accepted step per credential.
 */
public final class Totp {

    public static final int DEFAULT_DIGITS = 6;
    public static final int DEFAULT_PERIOD_SECONDS = 30;
    public static final int DEFAULT_SECRET_BYTES = 20;
    public static final int DEFAULT_ALLOWED_DRIFT_STEPS = 1;

    private static final String HMAC_SHA1 = "HmacSHA1";
    private static final String BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final SecureRandom RANDOM = new SecureRandom();

    private Totp() {
    }

    /** Generates a new 160-bit secret encoded as unpadded Base32. */
    public static String generateSecret() {
        return generateSecret(DEFAULT_SECRET_BYTES);
    }

    /** Generates a new secret of {@code byteLength} random bytes encoded as unpadded Base32. */
    public static String generateSecret(int byteLength) {
        if (byteLength < 10) {
            throw new IllegalArgumentException("TOTP secret must be at least 10 bytes");
        }
        byte[] bytes = new byte[byteLength];
        RANDOM.nextBytes(bytes);
        return Base32.encode(bytes);
    }

    /** Generates the current code for the given secret and time (default 6 digits/30s). */
    public static String generateCode(String base32Secret, Instant time) {
        return generateCode(base32Secret, time, DEFAULT_DIGITS, DEFAULT_PERIOD_SECONDS);
    }

    /**
     * Generates the TOTP code for the given secret at {@code time}.
     *
     * @throws IllegalArgumentException for an invalid secret, digits count or period
     */
    public static String generateCode(String base32Secret, Instant time, int digits, int periodSeconds) {
        Objects.requireNonNull(time, "time must not be null");
        validateParameters(digits, periodSeconds);
        long step = Math.floorDiv(time.getEpochSecond(), (long) periodSeconds);
        return generateCodeAtStep(base32Secret, step, digits);
    }

    /** Generates the code for an explicit time step (useful for RFC vector tests). */
    public static String generateCodeAtStep(String base32Secret, long step, int digits) {
        validateDigits(digits);
        if (step < 0) {
            throw new IllegalArgumentException("TOTP time step must not be negative");
        }
        return hotp(Base32.decode(base32Secret), step, digits);
    }

    /**
     * Verifies a user-supplied code allowing {@code allowedDriftSteps} steps of clock skew in
     * either direction. Returns {@code false} (never throws) for malformed input.
     */
    public static boolean verify(String base32Secret, String code, Instant time,
                                 int digits, int periodSeconds, int allowedDriftSteps) {
        if (base32Secret == null || base32Secret.isBlank() || code == null || time == null) {
            return false;
        }
        try {
            validateParameters(digits, periodSeconds);
        } catch (IllegalArgumentException e) {
            return false;
        }
        String candidate = code.trim();
        if (candidate.length() != digits) {
            return false;
        }
        for (int i = 0; i < candidate.length(); i++) {
            if (!Character.isDigit(candidate.charAt(i))) {
                return false;
            }
        }
        byte[] secret;
        try {
            secret = Base32.decode(base32Secret);
        } catch (IllegalArgumentException e) {
            return false;
        }
        long currentStep = Math.floorDiv(time.getEpochSecond(), (long) periodSeconds);
        int drift = Math.max(0, allowedDriftSteps);
        byte[] candidateBytes = candidate.getBytes(StandardCharsets.UTF_8);
        for (int offset = -drift; offset <= drift; offset++) {
            long step = currentStep + offset;
            if (step < 0) {
                continue;
            }
            String expected = hotp(secret, step, digits);
            if (MessageDigest.isEqual(candidateBytes, expected.getBytes(StandardCharsets.UTF_8))) {
                return true;
            }
        }
        return false;
    }

    /** Builds an {@code otpauth://} provisioning URI (defaults: SHA1, 6 digits, 30s). */
    public static String otpAuthUri(String issuer, String accountName, String base32Secret) {
        return otpAuthUri(issuer, accountName, base32Secret, DEFAULT_DIGITS, DEFAULT_PERIOD_SECONDS);
    }

    /** Builds an {@code otpauth://} provisioning URI. */
    public static String otpAuthUri(String issuer, String accountName, String base32Secret,
                                    int digits, int periodSeconds) {
        Objects.requireNonNull(accountName, "accountName must not be null");
        Objects.requireNonNull(base32Secret, "base32Secret must not be null");
        validateParameters(digits, periodSeconds);
        String effectiveIssuer = issuer != null && !issuer.isBlank() ? issuer : "Holon SaaS";
        String label = encodeUriComponent(effectiveIssuer) + ":" + encodeUriComponent(accountName);
        return "otpauth://totp/" + label
                + "?secret=" + base32Secret
                + "&issuer=" + encodeUriComponent(effectiveIssuer)
                + "&algorithm=SHA1"
                + "&digits=" + digits
                + "&period=" + periodSeconds;
    }

    public static String base32Encode(byte[] bytes) {
        return Base32.encode(bytes);
    }

    public static byte[] base32Decode(String encoded) {
        return Base32.decode(encoded);
    }

    // ── Core HOTP ────────────────────────────────────────────────────────────

    private static String hotp(byte[] key, long counter, int digits) {
        try {
            byte[] counterBytes = new byte[8];
            long value = counter;
            for (int i = 7; i >= 0; i--) {
                counterBytes[i] = (byte) (value & 0xffL);
                value >>= 8;
            }
            Mac mac = Mac.getInstance(HMAC_SHA1);
            mac.init(new SecretKeySpec(key, HMAC_SHA1));
            byte[] hash = mac.doFinal(counterBytes);
            int offset = hash[hash.length - 1] & 0x0f;
            long binary = ((long) (hash[offset] & 0x7f) << 24)
                    | ((long) (hash[offset + 1] & 0xff) << 16)
                    | ((long) (hash[offset + 2] & 0xff) << 8)
                    | (long) (hash[offset + 3] & 0xff);
            long modulus = 1L;
            for (int i = 0; i < digits; i++) {
                modulus *= 10L;
            }
            long otp = binary % modulus;
            return String.format("%0" + digits + "d", otp);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA1 is required by every Java runtime", e);
        }
    }

    private static void validateParameters(int digits, int periodSeconds) {
        validateDigits(digits);
        if (periodSeconds <= 0) {
            throw new IllegalArgumentException("TOTP period must be positive");
        }
    }

    private static void validateDigits(int digits) {
        if (digits < 4 || digits > 10) {
            throw new IllegalArgumentException("TOTP digits must be between 4 and 10");
        }
    }

    private static String encodeUriComponent(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** Minimal RFC 4648 Base32 codec (unpadded output, tolerant decoder). */
    private static final class Base32 {

        private Base32() {
        }

        static String encode(byte[] data) {
            Objects.requireNonNull(data, "data must not be null");
            StringBuilder sb = new StringBuilder((data.length * 8 + 4) / 5);
            int buffer = 0;
            int bitsLeft = 0;
            for (byte b : data) {
                buffer = (buffer << 8) | (b & 0xff);
                bitsLeft += 8;
                while (bitsLeft >= 5) {
                    sb.append(BASE32_ALPHABET.charAt((buffer >> (bitsLeft - 5)) & 0x1f));
                    bitsLeft -= 5;
                }
            }
            if (bitsLeft > 0) {
                sb.append(BASE32_ALPHABET.charAt((buffer << (5 - bitsLeft)) & 0x1f));
            }
            return sb.toString();
        }

        static byte[] decode(String encoded) {
            if (encoded == null) {
                throw new IllegalArgumentException("Base32 input must not be null");
            }
            String clean = encoded.replace(" ", "")
                    .replace("=", "")
                    .trim()
                    .toUpperCase(Locale.ROOT);
            if (clean.isEmpty()) {
                throw new IllegalArgumentException("Base32 input must not be empty");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream((clean.length() * 5) / 8);
            int buffer = 0;
            int bitsLeft = 0;
            for (int i = 0; i < clean.length(); i++) {
                char c = clean.charAt(i);
                int value = BASE32_ALPHABET.indexOf(c);
                if (value < 0) {
                    throw new IllegalArgumentException("Invalid Base32 character: " + c);
                }
                buffer = (buffer << 5) | value;
                bitsLeft += 5;
                if (bitsLeft >= 8) {
                    out.write((buffer >> (bitsLeft - 8)) & 0xff);
                    bitsLeft -= 8;
                }
            }
            return out.toByteArray();
        }
    }
}

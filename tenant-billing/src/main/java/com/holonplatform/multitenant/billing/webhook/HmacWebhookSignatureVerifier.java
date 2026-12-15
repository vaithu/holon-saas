package com.holonplatform.multitenant.billing.webhook;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Provider-neutral HMAC-SHA256 webhook signature verifier.
 *
 * <h2>Signed payload</h2>
 * <p>When a timestamp header is configured (the default {@code X-Timestamp}), the MAC covers
 * {@code timestamp + "." + rawBody} — the same construction used by major providers — and the
 * timestamp must be within {@code tolerance} of the current clock. This prevents a captured
 * request from being replayed later. The timestamp header accepts either epoch seconds or an
 * ISO-8601 instant.
 *
 * <p>When {@code timestampHeader} is {@code null} the MAC covers the raw body only and no
 * freshness check is possible; this is a documented opt-out for providers that do not sign a
 * timestamp, and loses replay protection.
 *
 * <h2>Fail closed</h2>
 * <p>A blank or null secret makes {@link #verify(PaymentWebhookRequest)} return {@code false}
 * for every request. There is no "skip verification" switch. Comparison uses
 * {@link MessageDigest#isEqual} so timing does not leak how much of the signature matched.
 */
public class HmacWebhookSignatureVerifier implements WebhookSignatureVerifier {

    public static final String DEFAULT_SIGNATURE_HEADER = "X-Signature";
    public static final String DEFAULT_SIGNATURE_PREFIX = "sha256=";
    public static final String DEFAULT_TIMESTAMP_HEADER = "X-Timestamp";
    public static final Duration DEFAULT_TOLERANCE = Duration.ofMinutes(5);

    private final String providerId;
    private final String secret;
    private final String signatureHeader;
    private final String signaturePrefix;
    private final String timestampHeader;
    private final Duration tolerance;
    private final Clock clock;

    /**
     * Verifier with framework defaults ({@code X-Signature: sha256=<hex>},
     * {@code X-Timestamp}, 5 minute tolerance, UTC system clock).
     *
     * @param providerId provider this verifier accepts events for
     * @param secret     shared HMAC secret; a null/blank secret fails closed
     */
    public HmacWebhookSignatureVerifier(String providerId, String secret) {
        this(providerId, secret, DEFAULT_SIGNATURE_HEADER, DEFAULT_SIGNATURE_PREFIX,
                DEFAULT_TIMESTAMP_HEADER, DEFAULT_TOLERANCE, Clock.systemUTC());
    }

    /**
     * Full constructor, primarily for tests (injecting a fixed {@link Clock}) and providers with
     * different header conventions.
     */
    public HmacWebhookSignatureVerifier(String providerId, String secret, String signatureHeader,
            String signaturePrefix, String timestampHeader, Duration tolerance, Clock clock) {
        this.providerId = Objects.requireNonNull(providerId, "providerId must not be null");
        this.secret = secret;
        this.signatureHeader = Objects.requireNonNull(signatureHeader, "signatureHeader must not be null");
        this.signaturePrefix = Objects.requireNonNull(signaturePrefix, "signaturePrefix must not be null");
        this.timestampHeader = timestampHeader;
        this.tolerance = Objects.requireNonNull(tolerance, "tolerance must not be null");
        if (tolerance.isNegative()) {
            throw new IllegalArgumentException("tolerance must not be negative");
        }
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @Override
    public boolean verify(PaymentWebhookRequest request) {
        if (request == null || !providerId.equals(request.providerId())) {
            return false;
        }
        if (secret == null || secret.isBlank()) {
            return false; // fail closed: no configured secret means nothing can be verified
        }
        Optional<String> signature = request.header(signatureHeader);
        if (signature.isEmpty() || signature.get().isBlank()) {
            return false;
        }

        String payload = request.rawBody();
        if (timestampHeader != null) {
            Optional<String> timestamp = request.header(timestampHeader);
            if (timestamp.isEmpty() || timestamp.get().isBlank()) {
                return false;
            }
            Instant signedAt = parseInstant(timestamp.get().trim());
            if (signedAt == null) {
                return false;
            }
            Duration age = Duration.between(signedAt, clock.instant()).abs();
            if (age.compareTo(tolerance) > 0) {
                return false;
            }
            payload = timestamp.get().trim() + "." + request.rawBody();
        }

        String expected = signaturePrefix + hmacHex(secret, payload);
        byte[] expectedBytes = expected.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8);
        byte[] providedBytes = signature.get().trim().toLowerCase(Locale.ROOT)
                .getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expectedBytes, providedBytes);
    }

    private static Instant parseInstant(String value) {
        try {
            return Instant.ofEpochSecond(Long.parseLong(value));
        } catch (NumberFormatException ignored) {
            // fall through to ISO-8601
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static String hmacHex(String secret, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return java.util.HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is not available in this JVM", e);
        }
    }
}

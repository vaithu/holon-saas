package com.holonplatform.multitenant.billing.webhook;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

/**
 * Unit tests for {@link HmacWebhookSignatureVerifier}.
 *
 * <p>Signature verification is the only thing standing between an attacker and invoice/subscription
 * state changes, so every failure mode must refuse: wrong secret, wrong provider, wrong signature,
 * missing headers, a stale (replayed) timestamp, and a tampered body. The happy paths (epoch
 * seconds and ISO-8601 timestamps) prove the verifier accepts what a well-behaved provider sends.
 */
class HmacWebhookSignatureVerifierTest {

    private static final String SECRET = "whsec_test_secret";
    private static final String PROVIDER = "stripe";
    private static final String BODY = "{\"id\":\"evt_1\",\"type\":\"invoice.paid\"}";
    private static final Instant NOW = Instant.parse("2025-01-01T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private final HmacWebhookSignatureVerifier verifier = new HmacWebhookSignatureVerifier(
            PROVIDER, SECRET, HmacWebhookSignatureVerifier.DEFAULT_SIGNATURE_HEADER,
            HmacWebhookSignatureVerifier.DEFAULT_SIGNATURE_PREFIX,
            HmacWebhookSignatureVerifier.DEFAULT_TIMESTAMP_HEADER,
            HmacWebhookSignatureVerifier.DEFAULT_TOLERANCE, CLOCK);

    private static PaymentWebhookRequest request(String providerId, String body, String signature,
            String timestamp) {
        Map<String, String> headers = new LinkedHashMap<>();
        if (signature != null) {
            headers.put("x-signature", signature);
        }
        if (timestamp != null) {
            headers.put("x-timestamp", timestamp);
        }
        return new PaymentWebhookRequest(providerId, body, headers);
    }

    private static String sign(String secret, String timestamp, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String payload = timestamp == null ? body : timestamp + "." + body;
            return "sha256=" + HexFormat.of()
                    .formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("accepts a correctly signed request with an epoch-seconds timestamp")
    void verify_validEpochTimestamp_accepts() {
        String timestamp = String.valueOf(NOW.minusSeconds(30).getEpochSecond());
        PaymentWebhookRequest request = request(PROVIDER, BODY, sign(SECRET, timestamp, BODY), timestamp);

        assertThat(verifier.verify(request)).isTrue();
    }

    @Test
    @DisplayName("accepts a correctly signed request with an ISO-8601 timestamp")
    void verify_validIsoTimestamp_accepts() {
        String timestamp = NOW.minusSeconds(30).toString();
        PaymentWebhookRequest request = request(PROVIDER, BODY, sign(SECRET, timestamp, BODY), timestamp);

        assertThat(verifier.verify(request)).isTrue();
    }

    @Test
    @DisplayName("header lookup is case-insensitive and the signature prefix is case-insensitive")
    void verify_signatureComparison_isCaseInsensitive() {
        String timestamp = String.valueOf(NOW.getEpochSecond());
        String signature = sign(SECRET, timestamp, BODY).toUpperCase(java.util.Locale.ROOT);
        PaymentWebhookRequest request = request(PROVIDER, BODY, signature, timestamp);

        assertThat(verifier.verify(request)).isTrue();
    }

    @Test
    @DisplayName("a signature made with a different secret is refused")
    void verify_wrongSecret_refuses() {
        String timestamp = String.valueOf(NOW.getEpochSecond());
        PaymentWebhookRequest request = request(PROVIDER, BODY,
                sign("whsec_other_secret", timestamp, BODY), timestamp);

        assertThat(verifier.verify(request)).isFalse();
    }

    @Test
    @DisplayName("a tampered body is refused")
    void verify_tamperedBody_refuses() {
        String timestamp = String.valueOf(NOW.getEpochSecond());
        String signature = sign(SECRET, timestamp, BODY);
        PaymentWebhookRequest tampered = request(PROVIDER,
                BODY.replace("invoice.paid", "invoice.payment_failed"), signature, timestamp);

        assertThat(verifier.verify(tampered)).isFalse();
    }

    @Test
    @DisplayName("an event from another provider id is refused")
    void verify_wrongProvider_refuses() {
        String timestamp = String.valueOf(NOW.getEpochSecond());
        PaymentWebhookRequest request = request("other-provider", BODY,
                sign(SECRET, timestamp, BODY), timestamp);

        assertThat(verifier.verify(request)).isFalse();
    }

    @Test
    @DisplayName("a missing signature header is refused")
    void verify_missingSignature_refuses() {
        String timestamp = String.valueOf(NOW.getEpochSecond());

        assertThat(verifier.verify(request(PROVIDER, BODY, null, timestamp))).isFalse();
    }

    @Test
    @DisplayName("a missing timestamp header is refused when replay protection is on")
    void verify_missingTimestamp_refuses() {
        String timestamp = String.valueOf(NOW.getEpochSecond());

        assertThat(verifier.verify(request(PROVIDER, BODY, sign(SECRET, timestamp, BODY), null))).isFalse();
    }

    @Test
    @DisplayName("a timestamp outside the tolerance window is refused as a replay")
    void verify_staleTimestamp_refuses() {
        String stale = String.valueOf(NOW.minus(Duration.ofMinutes(10)).getEpochSecond());
        PaymentWebhookRequest request = request(PROVIDER, BODY, sign(SECRET, stale, BODY), stale);

        assertThat(verifier.verify(request)).isFalse();
    }

    @Test
    @DisplayName("an unparseable timestamp is refused")
    void verify_unparseableTimestamp_refuses() {
        String timestamp = "not-a-timestamp";
        PaymentWebhookRequest request = request(PROVIDER, BODY, sign(SECRET, timestamp, BODY), timestamp);

        assertThat(verifier.verify(request)).isFalse();
    }

    @Test
    @DisplayName("a blank secret fails closed: nothing can be verified")
    void verify_blankSecret_refuses() {
        HmacWebhookSignatureVerifier noSecret = new HmacWebhookSignatureVerifier(PROVIDER, "   ",
                HmacWebhookSignatureVerifier.DEFAULT_SIGNATURE_HEADER,
                HmacWebhookSignatureVerifier.DEFAULT_SIGNATURE_PREFIX,
                HmacWebhookSignatureVerifier.DEFAULT_TIMESTAMP_HEADER,
                HmacWebhookSignatureVerifier.DEFAULT_TOLERANCE, CLOCK);
        String timestamp = String.valueOf(NOW.getEpochSecond());

        // A signature is built with a real secret: javax.crypto rejects an empty key, and the
        // point of this test is that a verifier configured with a blank secret refuses even a
        // signature that would be valid for some other secret.
        String validLooking = sign(SECRET, timestamp, BODY);

        assertThat(noSecret.verify(request(PROVIDER, BODY, validLooking, timestamp))).isFalse();
        assertThat(noSecret.verify(request(PROVIDER, BODY, "sha256=deadbeef", timestamp))).isFalse();
    }

    @Test
    @DisplayName("a null request is refused rather than throwing")
    void verify_nullRequest_refuses() {
        assertThat(verifier.verify(null)).isFalse();
    }

    @Test
    @DisplayName("a null timestamp header configures the documented replay-protection opt-out")
    void verify_nullTimestampHeader_signsRawBodyOnly() {
        HmacWebhookSignatureVerifier noTimestamp = new HmacWebhookSignatureVerifier(PROVIDER, SECRET,
                HmacWebhookSignatureVerifier.DEFAULT_SIGNATURE_HEADER,
                HmacWebhookSignatureVerifier.DEFAULT_SIGNATURE_PREFIX, null,
                HmacWebhookSignatureVerifier.DEFAULT_TOLERANCE, CLOCK);

        assertThat(noTimestamp.verify(request(PROVIDER, BODY, sign(SECRET, null, BODY), null))).isTrue();
    }

    @Test
    @DisplayName("custom header names and prefix are honoured")
    void verify_customHeadersAndPrefix_accepts() {
        HmacWebhookSignatureVerifier custom = new HmacWebhookSignatureVerifier(PROVIDER, SECRET,
                "X-Custom-Signature", "v1=", "X-Custom-Timestamp", Duration.ofMinutes(1), CLOCK);
        String timestamp = String.valueOf(NOW.getEpochSecond());
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-Custom-Signature", "v1=" + sign(SECRET, timestamp, BODY).substring("sha256=".length()));
        headers.put("X-Custom-Timestamp", timestamp);

        assertThat(custom.verify(new PaymentWebhookRequest(PROVIDER, BODY, headers))).isTrue();
    }

    @Test
    @DisplayName("a negative tolerance is rejected at construction")
    void constructor_rejectsNegativeTolerance() {
        assertThatIllegalArgumentException().isThrownBy(() -> new HmacWebhookSignatureVerifier(
                PROVIDER, SECRET, HmacWebhookSignatureVerifier.DEFAULT_SIGNATURE_HEADER,
                HmacWebhookSignatureVerifier.DEFAULT_SIGNATURE_PREFIX,
                HmacWebhookSignatureVerifier.DEFAULT_TIMESTAMP_HEADER, Duration.ofSeconds(-1), CLOCK));
    }
}

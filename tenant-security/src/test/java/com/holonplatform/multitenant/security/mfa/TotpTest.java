package com.holonplatform.multitenant.security.mfa;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link Totp} against the RFC 6238 Appendix B SHA-1 test vectors.
 */
class TotpTest {

    /** ASCII "12345678901234567890", the RFC 6238 SHA-1 test secret. */
    private static final byte[] RFC_SECRET_ASCII =
            "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
    private static final String RFC_SECRET_BASE32 = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";

    @Test
    void base32DecodeMatchesRfcSecret() {
        assertThat(Totp.base32Decode(RFC_SECRET_BASE32)).isEqualTo(RFC_SECRET_ASCII);
        assertThat(Totp.base32Encode(RFC_SECRET_ASCII)).isEqualTo(RFC_SECRET_BASE32);
    }

    @Test
    void rfc6238Sha1VectorsWith8Digits() {
        // RFC 6238 Appendix B (SHA-1), 8-digit outputs.
        assertThat(Totp.generateCode(RFC_SECRET_BASE32, Instant.ofEpochSecond(59L), 8, 30))
                .isEqualTo("94287082");
        assertThat(Totp.generateCode(RFC_SECRET_BASE32, Instant.ofEpochSecond(1111111109L), 8, 30))
                .isEqualTo("07081804");
        assertThat(Totp.generateCode(RFC_SECRET_BASE32, Instant.ofEpochSecond(1111111111L), 8, 30))
                .isEqualTo("14050471");
        assertThat(Totp.generateCode(RFC_SECRET_BASE32, Instant.ofEpochSecond(1234567890L), 8, 30))
                .isEqualTo("89005924");
        assertThat(Totp.generateCode(RFC_SECRET_BASE32, Instant.ofEpochSecond(2000000000L), 8, 30))
                .isEqualTo("69279037");
        assertThat(Totp.generateCode(RFC_SECRET_BASE32, Instant.ofEpochSecond(20000000000L), 8, 30))
                .isEqualTo("65353130");
    }

    @Test
    void generates6DigitCodesAtSameSteps() {
        // 6-digit outputs are the trailing 6 digits of the 8-digit RFC vectors.
        assertThat(Totp.generateCode(RFC_SECRET_BASE32, Instant.ofEpochSecond(59L)))
                .isEqualTo("287082");
        assertThat(Totp.generateCode(RFC_SECRET_BASE32, Instant.ofEpochSecond(1111111109L)))
                .isEqualTo("081804");
    }

    @Test
    void verifyAcceptsCurrentAndAdjacentStepsOnly() {
        Instant t = Instant.ofEpochSecond(1111111109L);
        String code = Totp.generateCode(RFC_SECRET_BASE32, t, 6, 30);

        assertThat(Totp.verify(RFC_SECRET_BASE32, code, t, 6, 30, 1)).isTrue();
        assertThat(Totp.verify(RFC_SECRET_BASE32, code, t.plusSeconds(30), 6, 30, 1)).isTrue();
        assertThat(Totp.verify(RFC_SECRET_BASE32, code, t.minusSeconds(30), 6, 30, 1)).isTrue();
        assertThat(Totp.verify(RFC_SECRET_BASE32, code, t.plusSeconds(60), 6, 30, 1)).isFalse();
        assertThat(Totp.verify(RFC_SECRET_BASE32, code, t, 6, 30, 0)).isTrue();
        assertThat(Totp.verify(RFC_SECRET_BASE32, code, t.plusSeconds(30), 6, 30, 0)).isFalse()
                .as("code belongs to the previous step once drift is not allowed");
    }

    @Test
    void verifyRejectsMalformedCodesAndSecrets() {
        Instant t = Instant.ofEpochSecond(59L);
        assertThat(Totp.verify(RFC_SECRET_BASE32, null, t, 6, 30, 1)).isFalse();
        assertThat(Totp.verify(RFC_SECRET_BASE32, "abcdef", t, 6, 30, 1)).isFalse();
        assertThat(Totp.verify(RFC_SECRET_BASE32, "12345", t, 6, 30, 1)).isFalse();
        assertThat(Totp.verify("not base32 !!", "287082", t, 6, 30, 1)).isFalse();
        assertThat(Totp.verify(null, "287082", t, 6, 30, 1)).isFalse();
    }

    @Test
    void generatedSecretIsValidBase32AndRoundTrips() {
        String secret = Totp.generateSecret();
        assertThat(secret).isNotBlank();
        byte[] decoded = Totp.base32Decode(secret);
        assertThat(decoded).hasSize(Totp.DEFAULT_SECRET_BYTES);
        assertThat(Totp.base32Encode(decoded)).isEqualTo(secret);

        Instant now = Instant.now();
        String code = Totp.generateCode(secret, now);
        assertThat(code).hasSize(6);
        assertThat(Totp.verify(secret, code, now, 6, 30, 1)).isTrue();
    }

    @Test
    void otpAuthUriCarriesStandardParameters() {
        String uri = Totp.otpAuthUri("Acme Corp", "jane@acme.com", RFC_SECRET_BASE32);
        assertThat(uri)
                .startsWith("otpauth://totp/")
                .contains("secret=" + RFC_SECRET_BASE32)
                .contains("issuer=Acme%20Corp")
                .contains("algorithm=SHA1")
                .contains("digits=6")
                .contains("period=30");
        assertThat(uri).contains("Acme%20Corp:jane%40acme.com");
    }
}

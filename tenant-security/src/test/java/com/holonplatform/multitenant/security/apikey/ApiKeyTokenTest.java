package com.holonplatform.multitenant.security.apikey;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests token formatting, parsing and hashing for {@link ApiKeyToken}.
 */
class ApiKeyTokenTest {

    @Test
    void formatAndParseRoundTrip() {
        String prefix = ApiKeyToken.newVisiblePrefix();
        String secret = ApiKeyToken.newSecret();
        String token = ApiKeyToken.format("acme", prefix, secret);

        Optional<ApiKeyToken.Parsed> parsed = ApiKeyToken.parse(token);
        assertThat(parsed).isPresent();
        assertThat(parsed.get().tenantId()).isEqualTo("acme");
        assertThat(parsed.get().prefix()).isEqualTo(prefix);
        assertThat(parsed.get().secret()).isEqualTo(secret);
    }

    @Test
    void visiblePrefixHasExpectedShapeAndSecretIsLongRandom() {
        String prefix = ApiKeyToken.newVisiblePrefix();
        assertThat(prefix).startsWith("hsk_");
        assertThat(prefix).hasSize(4 + ApiKeyToken.PREFIX_RANDOM_LENGTH);
        assertThat(prefix.substring(4)).matches("[A-Za-z0-9]+");

        String secret = ApiKeyToken.newSecret();
        assertThat(secret.length()).isGreaterThanOrEqualTo(40);
        assertThat(ApiKeyToken.newSecret()).isNotEqualTo(secret);
    }

    @Test
    void parseRejectsMalformedTokens() {
        assertThat(ApiKeyToken.parse(null)).isEmpty();
        assertThat(ApiKeyToken.parse("")).isEmpty();
        assertThat(ApiKeyToken.parse("no-dots")).isEmpty();
        assertThat(ApiKeyToken.parse("hsk_1234.acme.secretvalue1234567890")).isEmpty();
        assertThat(ApiKeyToken.parse("hsk_ABCDEFGH.ACME.secretvalue1234567890")).isEmpty();
        String prefix = ApiKeyToken.newVisiblePrefix();
        assertThat(ApiKeyToken.parse(prefix + ".acme.short")).isEmpty();
        assertThat(ApiKeyToken.parse(prefix + ".." + ApiKeyToken.newSecret())).isEmpty();
    }

    @Test
    void hashingIsDeterministicAndComparisonIsConstantTimeStyle() {
        String secret = ApiKeyToken.newSecret();
        String hash = ApiKeyToken.hashSecret(secret);
        assertThat(hash).hasSize(64);
        assertThat(ApiKeyToken.hashSecret(secret)).isEqualTo(hash);
        assertThat(ApiKeyToken.secretMatches(secret, hash)).isTrue();
        assertThat(ApiKeyToken.secretMatches(secret + "x", hash)).isFalse();
        assertThat(ApiKeyToken.secretMatches(null, hash)).isFalse();
        assertThat(ApiKeyToken.secretMatches(secret, null)).isFalse();
    }
}

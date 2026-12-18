package com.holonplatform.multitenant.signup.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.signup.AccountCredentialsStore;
import com.holonplatform.multitenant.signup.password.PasswordPolicy;
import com.holonplatform.multitenant.signup.password.PasswordPolicyException;
import com.holonplatform.multitenant.signup.password.PasswordResetException;
import com.holonplatform.multitenant.signup.password.PasswordResetSender;
import com.holonplatform.multitenant.signup.password.PasswordResetToken;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DefaultPasswordResetServiceTest {

    private static final String TENANT = "acme";

    /**
     * Password reset is tenant-scoped: the service refuses a caller-supplied tenant id when nothing
     * is bound, so a test starts with the tenant it acts on.
     */
    @BeforeEach
    void bindTenant() {
        TenantContext.set(TenantDetails.builder(TENANT).build());
    }
    private static final String EMAIL = "alice@acme.test";

    private Map<String, PasswordResetToken> tokens;
    private PasswordResetTokenStore tokenStore;
    private InMemoryCredentialsStore credentialsStore;
    private PasswordEncoder passwordEncoder;
    private PasswordResetSender sender;
    private DefaultPasswordResetService service;

    @BeforeEach
    void setUp() {
        tokens = new ConcurrentHashMap<>();
        tokenStore = mock(PasswordResetTokenStore.class);

        when(tokenStore.findByHash(anyString())).thenAnswer(inv ->
                Optional.ofNullable(tokens.get(inv.getArgument(0, String.class))));
        doAnswer(inv -> {
            PasswordResetToken newToken = inv.getArgument(0);
            Instant now = newToken.getCreatedAt();
            tokens.values().stream()
                    .filter(t -> t.getTenantId().equals(newToken.getTenantId())
                            && t.getEmail().equalsIgnoreCase(newToken.getEmail())
                            && t.getUsedAt() == null
                            && t.getInvalidatedAt() == null)
                    .forEach(t -> t.setInvalidatedAt(now));
            tokens.put(newToken.getTokenHash(), newToken);
            return null;
        }).when(tokenStore).replaceActiveToken(any(PasswordResetToken.class));
        when(tokenStore.consume(anyString(), any(Instant.class))).thenAnswer(inv -> {
            String hash = inv.getArgument(0, String.class);
            Instant now = inv.getArgument(1, Instant.class);
            PasswordResetToken token = tokens.get(hash);
            if (token == null || token.getUsedAt() != null || token.getInvalidatedAt() != null) {
                return false;
            }
            token.setUsedAt(now);
            tokens.values().stream()
                    .filter(t -> !t.getTokenHash().equals(hash)
                            && t.getTenantId().equals(token.getTenantId())
                            && t.getEmail().equalsIgnoreCase(token.getEmail())
                            && t.getUsedAt() == null
                            && t.getInvalidatedAt() == null)
                    .forEach(t -> t.setInvalidatedAt(now));
            return true;
        });

        credentialsStore = new InMemoryCredentialsStore();
        passwordEncoder = mock(PasswordEncoder.class);
        when(passwordEncoder.encode(anyString())).thenAnswer(inv -> "enc:" + inv.getArgument(0, String.class));
        when(passwordEncoder.matches(anyString(), anyString())).thenAnswer(inv ->
                inv.getArgument(1, String.class).equals("enc:" + inv.getArgument(0, String.class)));
        sender = mock(PasswordResetSender.class);

        service = new DefaultPasswordResetService(tokenStore, credentialsStore, passwordEncoder,
                sender, Duration.ofHours(1));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ── requestReset ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("requestReset stores only the SHA-256 hash, returns the raw token and sends it")
    void requestReset_existingAccount() {
        credentialsStore.put(TENANT, EMAIL, "enc:OldPass1!");

        String rawToken = service.requestReset(TENANT, "Alice@Acme.Test");

        assertThat(rawToken).isNotBlank();
        assertThat(tokens).containsKey(sha256(rawToken));
        assertThat(tokens).doesNotContainKey(rawToken);
        PasswordResetToken stored = tokens.get(sha256(rawToken));
        assertThat(stored.getTenantId()).isEqualTo(TENANT);
        assertThat(stored.getEmail()).isEqualTo(EMAIL);
        assertThat(stored.getExpiresAt()).isAfter(Instant.now());
        assertThat(stored.getUsedAt()).isNull();
        assertThat(stored.getInvalidatedAt()).isNull();
        verify(sender).send(TENANT, EMAIL, rawToken);
        assertThat(credentialsStore.platformScopeOnLastCall).isTrue();
    }

    @Test
    @DisplayName("requestReset for an unknown account returns a token but persists/sends nothing")
    void requestReset_unknownAccount_observablySame() {
        String rawToken = service.requestReset(TENANT, "nobody@acme.test");

        assertThat(rawToken).isNotBlank();
        assertThat(tokens).isEmpty();
        verify(sender, org.mockito.Mockito.never()).send(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("requestReset invalidates the previous outstanding token for the same email")
    void requestReset_invalidatesOlderTokens() {
        credentialsStore.put(TENANT, EMAIL, "enc:OldPass1!");
        String first = service.requestReset(TENANT, EMAIL);
        String second = service.requestReset(TENANT, EMAIL);

        assertThat(tokens.get(sha256(first)).getInvalidatedAt()).isNotNull();
        assertThat(tokens.get(sha256(second)).getInvalidatedAt()).isNull();
        assertThatThrownBy(() -> service.confirmReset(TENANT, first, "NewPass2!"))
                .isInstanceOf(PasswordResetException.class);
        service.confirmReset(TENANT, second, "NewPass2!");
        assertThat(credentialsStore.passwords.get(TENANT + "|" + EMAIL)).isEqualTo("enc:NewPass2!");
    }

    // ── confirmReset ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("confirmReset updates the credential via the platform store and consumes the token")
    void confirmReset_success() {
        credentialsStore.put(TENANT, EMAIL, "enc:OldPass1!");
        String rawToken = service.requestReset(TENANT, EMAIL);

        service.confirmReset(TENANT, rawToken, "NewPass2!");

        assertThat(credentialsStore.passwords.get(TENANT + "|" + EMAIL)).isEqualTo("enc:NewPass2!");
        assertThat(credentialsStore.platformScopeOnLastCall).isTrue();
        assertThat(tokens.get(sha256(rawToken)).getUsedAt()).isNotNull();
    }

    @Test
    @DisplayName("confirmReset invalidates sibling tokens for the same tenant/email")
    void confirmReset_invalidatesSiblings() {
        credentialsStore.put(TENANT, EMAIL, "enc:OldPass1!");
        String rawToken = service.requestReset(TENANT, EMAIL);
        String siblingHash = sha256("sibling-raw-token");
        PasswordResetToken sibling = PasswordResetToken.issue(
                siblingHash, TENANT, EMAIL, Instant.now(), Duration.ofHours(1));
        tokens.put(siblingHash, sibling);

        service.confirmReset(TENANT, rawToken, "NewPass2!");

        assertThat(sibling.getInvalidatedAt()).isNotNull();
        assertThat(sibling.getUsedAt()).isNull();
    }

    @Test
    @DisplayName("confirmReset rejects unknown, used and expired tokens")
    void confirmReset_rejectsInvalidTokens() {
        credentialsStore.put(TENANT, EMAIL, "enc:OldPass1!");

        assertThatThrownBy(() -> service.confirmReset(TENANT, "unknown-token", "NewPass2!"))
                .isInstanceOf(PasswordResetException.class);

        String rawToken = service.requestReset(TENANT, EMAIL);
        service.confirmReset(TENANT, rawToken, "NewPass2!");
        assertThatThrownBy(() -> service.confirmReset(TENANT, rawToken, "Another3!"))
                .isInstanceOf(PasswordResetException.class);

        String expired = service.requestReset(TENANT, EMAIL);
        tokens.get(sha256(expired)).setExpiresAt(Instant.now().minusSeconds(1));
        assertThatThrownBy(() -> service.confirmReset(TENANT, expired, "Another3!"))
                .isInstanceOf(PasswordResetException.class);
    }

    @Test
    @DisplayName("confirmReset rejects a token presented under another tenant id")
    void confirmReset_rejectsCrossTenantToken() {
        credentialsStore.put(TENANT, EMAIL, "enc:OldPass1!");
        String rawToken = service.requestReset(TENANT, EMAIL);

        // Bind the tenant the token is presented under, so the tenant guard passes and it is the
        // service's own token/tenant check that rejects it.
        TenantContext.set(TenantDetails.builder("other").build());
        assertThatThrownBy(() -> service.confirmReset("other", rawToken, "NewPass2!"))
                .isInstanceOf(PasswordResetException.class);
        TenantContext.set(TenantDetails.builder(TENANT).build());
        assertThat(credentialsStore.passwords.get(TENANT + "|" + EMAIL)).isEqualTo("enc:OldPass1!");
    }

    @Test
    @DisplayName("confirmReset enforces PasswordPolicy and leaves the token usable afterwards")
    void confirmReset_enforcesPasswordPolicy() {
        credentialsStore.put(TENANT, EMAIL, "enc:OldPass1!");
        String rawToken = service.requestReset(TENANT, EMAIL);

        assertThatThrownBy(() -> service.confirmReset(TENANT, rawToken, "short"))
                .isInstanceOf(PasswordPolicyException.class)
                .hasMessage(PasswordPolicy.MESSAGE_TOO_SHORT);
        assertThat(tokens.get(sha256(rawToken)).getUsedAt()).isNull();
        assertThat(credentialsStore.passwords.get(TENANT + "|" + EMAIL)).isEqualTo("enc:OldPass1!");
    }

    @Test
    @DisplayName("confirmReset refuses reusing the current password")
    void confirmReset_refusesPasswordReuse() {
        credentialsStore.put(TENANT, EMAIL, "enc:OldPass1!");
        String rawToken = service.requestReset(TENANT, EMAIL);

        assertThatThrownBy(() -> service.confirmReset(TENANT, rawToken, "OldPass1!"))
                .isInstanceOf(PasswordResetException.class)
                .hasMessageContaining("different");
        assertThat(tokens.get(sha256(rawToken)).getUsedAt()).isNull();
    }

    @Test
    @DisplayName("confirmReset fails closed when the credential store cannot find the account")
    void confirmReset_failsClosedWhenAccountDisappeared() {
        credentialsStore.put(TENANT, EMAIL, "enc:OldPass1!");
        String rawToken = service.requestReset(TENANT, EMAIL);
        credentialsStore.passwords.clear();

        assertThatThrownBy(() -> service.confirmReset(TENANT, rawToken, "NewPass2!"))
                .isInstanceOf(PasswordResetException.class);
    }

    // ── changePassword ────────────────────────────────────────────────────────

    @Test
    @DisplayName("changePassword verifies the current password before updating")
    void changePassword_success() {
        credentialsStore.put(TENANT, EMAIL, "enc:OldPass1!");

        service.changePassword(TENANT, "Alice@Acme.Test", "OldPass1!", "NewPass2!");

        assertThat(credentialsStore.passwords.get(TENANT + "|" + EMAIL)).isEqualTo("enc:NewPass2!");
        assertThat(credentialsStore.platformScopeOnLastCall).isTrue();
    }

    @Test
    @DisplayName("changePassword rejects a wrong current password")
    void changePassword_wrongCurrentPassword() {
        credentialsStore.put(TENANT, EMAIL, "enc:OldPass1!");

        assertThatThrownBy(() -> service.changePassword(TENANT, EMAIL, "WrongPass1!", "NewPass2!"))
                .isInstanceOf(PasswordResetException.class)
                .hasMessageContaining("Current password is incorrect");
        assertThat(credentialsStore.passwords.get(TENANT + "|" + EMAIL)).isEqualTo("enc:OldPass1!");
    }

    @Test
    @DisplayName("changePassword enforces PasswordPolicy")
    void changePassword_enforcesPolicy() {
        credentialsStore.put(TENANT, EMAIL, "enc:OldPass1!");

        assertThatThrownBy(() -> service.changePassword(TENANT, EMAIL, "OldPass1!", "onlyletters"))
                .isInstanceOf(PasswordPolicyException.class)
                .hasMessage(PasswordPolicy.MESSAGE_COMPOSITION);
        assertThat(credentialsStore.passwords.get(TENANT + "|" + EMAIL)).isEqualTo("enc:OldPass1!");
    }

    @Test
    @DisplayName("changePassword refuses reusing the same password")
    void changePassword_refusesReuse() {
        credentialsStore.put(TENANT, EMAIL, "enc:OldPass1!");

        assertThatThrownBy(() -> service.changePassword(TENANT, EMAIL, "OldPass1!", "OldPass1!"))
                .isInstanceOf(PasswordResetException.class)
                .hasMessageContaining("different");
        assertThat(credentialsStore.passwords.get(TENANT + "|" + EMAIL)).isEqualTo("enc:OldPass1!");
    }

    @Test
    @DisplayName("changePassword rejects a known account mismatch via tenant context")
    void changePassword_rejectsMismatchedTenantContext() {
        credentialsStore.put(TENANT, EMAIL, "enc:OldPass1!");
        TenantContext.set(TenantDetails.builder("other").build());

        assertThatThrownBy(() -> service.changePassword(TENANT, EMAIL, "OldPass1!", "NewPass2!"))
                .isInstanceOf(com.holonplatform.multitenant.exception.TenantMismatchException.class);
    }

    // ── Support ───────────────────────────────────────────────────────────────

    static class InMemoryCredentialsStore implements AccountCredentialsStore {

        final Map<String, String> passwords = new ConcurrentHashMap<>();
        boolean platformScopeOnLastCall;

        void put(String tenantId, String email, String encodedPassword) {
            passwords.put(key(tenantId, email), encodedPassword);
        }

        private static String key(String tenantId, String email) {
            return tenantId + "|" + email.trim().toLowerCase(Locale.ROOT);
        }

        @Override
        public boolean existsByEmail(String tenantId, String email) {
            return passwords.containsKey(key(tenantId, email));
        }

        @Override
        public void save(String tenantId, String email, String encodedPassword) {
            put(tenantId, email, encodedPassword);
        }

        @Override
        public Optional<String> findEncodedPassword(String tenantId, String email) {
            platformScopeOnLastCall = TenantContext.isPlatformScope();
            return Optional.ofNullable(passwords.get(key(tenantId, email)));
        }

        @Override
        public void updatePassword(String tenantId, String email, String encodedPassword) {
            platformScopeOnLastCall = TenantContext.isPlatformScope();
            put(tenantId, email, encodedPassword);
        }
    }
}

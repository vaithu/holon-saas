package com.holonplatform.multitenant.users.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.exception.TenantMismatchException;
import com.holonplatform.multitenant.users.EmailVerificationException;
import com.holonplatform.multitenant.users.EmailVerificationSender;
import com.holonplatform.multitenant.users.EmailVerificationToken;
import com.holonplatform.multitenant.users.TenantRole;
import com.holonplatform.multitenant.users.TenantUser;
import com.holonplatform.multitenant.users.TenantUserService;
import com.holonplatform.multitenant.users.TenantUserStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DefaultEmailVerificationServiceTest {

    private static final String TENANT = "acme";
    private static final String EMAIL = "alice@acme.test";

    private Map<String, EmailVerificationToken> tokens;
    private EmailVerificationTokenDatastoreHelper tokenHelper;
    private TenantUserDatastoreHelper userHelper;
    private TenantUserService userService;
    private EmailVerificationSender sender;
    private DefaultEmailVerificationService service;
    private TenantUser user;

    @BeforeEach
    void setUp() {
        tokens = new ConcurrentHashMap<>();
        tokenHelper = mock(EmailVerificationTokenDatastoreHelper.class);
        when(tokenHelper.findByHash(anyString())).thenAnswer(inv ->
                Optional.ofNullable(tokens.get(inv.getArgument(0, String.class))));
        doAnswer(inv -> {
            EmailVerificationToken newToken = inv.getArgument(0);
            Instant now = newToken.getCreatedAt();
            tokens.values().stream()
                    .filter(t -> t.getTenantId().equals(newToken.getTenantId())
                            && t.getEmail().equalsIgnoreCase(newToken.getEmail())
                            && t.getUsedAt() == null
                            && t.getInvalidatedAt() == null)
                    .forEach(t -> t.setInvalidatedAt(now));
            tokens.put(newToken.getTokenHash(), newToken);
            return null;
        }).when(tokenHelper).replaceActiveToken(any(EmailVerificationToken.class));
        when(tokenHelper.consume(anyString(), any(Instant.class))).thenAnswer(inv -> {
            String hash = inv.getArgument(0, String.class);
            Instant now = inv.getArgument(1, Instant.class);
            EmailVerificationToken token = tokens.get(hash);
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

        user = TenantUser.builder("u1", TENANT, EMAIL)
                .role(TenantRole.MEMBER)
                .status(TenantUserStatus.ACTIVE)
                .build();
        userHelper = mock(TenantUserDatastoreHelper.class);
        when(userHelper.findByTenantIdAndEmailIgnoreCase(anyString(), anyString()))
                .thenAnswer(inv -> Optional.ofNullable(user));
        userService = mock(TenantUserService.class);
        sender = mock(EmailVerificationSender.class);

        service = new DefaultEmailVerificationService(tokenHelper, userHelper, userService,
                sender, Duration.ofHours(2));
        TenantContext.set(TenantDetails.builder(TENANT).build());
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

    @Test
    @DisplayName("requestVerification stores only the SHA-256 hash, returns the raw token and sends it")
    void requestVerification_success() {
        String rawToken = service.requestVerification(TENANT, "Alice@Acme.Test");

        assertThat(rawToken).isNotBlank();
        assertThat(tokens).containsKey(sha256(rawToken));
        assertThat(tokens).doesNotContainKey(rawToken);
        EmailVerificationToken stored = tokens.get(sha256(rawToken));
        assertThat(stored.getTenantId()).isEqualTo(TENANT);
        assertThat(stored.getEmail()).isEqualTo(EMAIL);
        assertThat(stored.getExpiresAt()).isAfter(Instant.now());
        verify(sender).send(TENANT, EMAIL, rawToken);
    }

    @Test
    @DisplayName("requestVerification invalidates the previous outstanding token")
    void requestVerification_replacesOlderToken() {
        String first = service.requestVerification(TENANT, EMAIL);
        String second = service.requestVerification(TENANT, EMAIL);

        assertThat(tokens.get(sha256(first)).getInvalidatedAt()).isNotNull();
        assertThat(tokens.get(sha256(second)).getInvalidatedAt()).isNull();
    }

    @Test
    @DisplayName("requestVerification for an unknown user returns a token without persisting/sending")
    void requestVerification_unknownUser() {
        when(userHelper.findByTenantIdAndEmailIgnoreCase(anyString(), anyString()))
                .thenReturn(Optional.empty());

        String rawToken = service.requestVerification(TENANT, "nobody@acme.test");

        assertThat(rawToken).isNotBlank();
        assertThat(tokens).isEmpty();
        verify(sender, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("requestVerification for an already verified user persists/sends nothing")
    void requestVerification_alreadyVerified() {
        user.setEmailVerified(true);

        String rawToken = service.requestVerification(TENANT, EMAIL);

        assertThat(rawToken).isNotBlank();
        assertThat(tokens).isEmpty();
        verify(sender, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("confirmVerification consumes the token and marks the email verified")
    void confirmVerification_success() {
        String rawToken = service.requestVerification(TENANT, EMAIL);

        service.confirmVerification(TENANT, rawToken);

        verify(userService).markEmailVerified(TENANT, EMAIL);
        assertThat(tokens.get(sha256(rawToken)).getUsedAt()).isNotNull();
    }

    @Test
    @DisplayName("confirmVerification invalidates sibling tokens")
    void confirmVerification_invalidatesSiblings() {
        String rawToken = service.requestVerification(TENANT, EMAIL);
        String siblingHash = sha256("sibling-token");
        EmailVerificationToken sibling = EmailVerificationToken.issue(
                siblingHash, TENANT, EMAIL, Instant.now(), Duration.ofHours(1));
        tokens.put(siblingHash, sibling);

        service.confirmVerification(TENANT, rawToken);

        assertThat(sibling.getInvalidatedAt()).isNotNull();
    }

    @Test
    @DisplayName("confirmVerification rejects unknown, used, expired and cross-tenant tokens")
    void confirmVerification_rejectsInvalidTokens() {
        assertThatThrownBy(() -> service.confirmVerification(TENANT, "unknown"))
                .isInstanceOf(EmailVerificationException.class);

        String rawToken = service.requestVerification(TENANT, EMAIL);
        service.confirmVerification(TENANT, rawToken);
        assertThatThrownBy(() -> service.confirmVerification(TENANT, rawToken))
                .isInstanceOf(EmailVerificationException.class);

        String expired = service.requestVerification(TENANT, EMAIL);
        tokens.get(sha256(expired)).setExpiresAt(Instant.now().minusSeconds(1));
        assertThatThrownBy(() -> service.confirmVerification(TENANT, expired))
                .isInstanceOf(EmailVerificationException.class);

        String crossTenant = service.requestVerification(TENANT, EMAIL);
        // A token issued for one workspace must not verify against another. The tenant guard now
        // rejects that before the token is even read, which is the earlier and stronger of the
        // two rejections this used to produce.
        assertThatThrownBy(() -> service.confirmVerification("other", crossTenant))
                .isInstanceOf(TenantMismatchException.class);
    }
}

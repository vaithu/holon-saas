package com.holonplatform.multitenant.signup.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.signup.AccountCredentialsStore;
import com.holonplatform.multitenant.signup.password.PasswordPolicy;
import com.holonplatform.multitenant.signup.password.PasswordResetException;
import com.holonplatform.multitenant.signup.password.PasswordResetSender;
import com.holonplatform.multitenant.signup.password.PasswordResetService;
import com.holonplatform.multitenant.signup.password.PasswordResetToken;
import com.holonplatform.multitenant.signup.password.PasswordResetTokens;
import com.holonplatform.multitenant.signup.password.PasswordChangedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Default {@link PasswordResetService} implementation.
 *
 * <h2>Why the methods are NOT {@code @Transactional}</h2>
 * <p>Resetting a password touches two schemas: the reset-token row in the caller's tenant schema
 * (through the tenant-aware Datastore) and the application-owned credentials row in the platform
 * schema (through {@link AccountCredentialsStore}, called inside
 * {@link TenantContext#callInPlatformScope}). A JPA transaction acquires its JDBC connection when
 * it begins and cannot switch schemas mid-transaction, so an outer {@code @Transactional} here
 * would route the credential update to the tenant schema (or vice versa). Instead each token
 * operation is its own short transaction inside {@link PasswordResetTokenStore}, and the platform
 * credential call runs outside any tenant transaction.
 *
 * <h2>Fail closed</h2>
 * <p>Unknown, expired, used, invalidated or cross-tenant tokens are all rejected with the same
 * generic {@link PasswordResetException}. A token is consumed <em>before</em> the credential is
 * updated, so a token that raced another confirmation cannot be redeemed twice; if the subsequent
 * credential update fails the token stays burned and the user has to request a new one.
 */
public class DefaultPasswordResetService implements PasswordResetService {

    private static final Logger log = LoggerFactory.getLogger(DefaultPasswordResetService.class);

    /** Default validity of a password-reset token. */
    public static final Duration DEFAULT_TOKEN_TTL = Duration.ofHours(1);

    private static final String GENERIC_TOKEN_ERROR = "Invalid or expired password reset token";

    private final PasswordResetTokenStore tokenStore;
    private final AccountCredentialsStore credentialsStore;
    private final PasswordEncoder passwordEncoder;
    private final PasswordResetSender sender;
    private final Duration tokenTtl;
    /** Optional: when present a {@link PasswordChangedEvent} is published after every change. */
    private final ApplicationEventPublisher eventPublisher;

    public DefaultPasswordResetService(PasswordResetTokenStore tokenStore,
                                       AccountCredentialsStore credentialsStore,
                                       PasswordEncoder passwordEncoder) {
        this(tokenStore, credentialsStore, passwordEncoder, null, DEFAULT_TOKEN_TTL);
    }

    public DefaultPasswordResetService(PasswordResetTokenStore tokenStore,
                                       AccountCredentialsStore credentialsStore,
                                       PasswordEncoder passwordEncoder,
                                       PasswordResetSender sender) {
        this(tokenStore, credentialsStore, passwordEncoder, sender, DEFAULT_TOKEN_TTL);
    }

    public DefaultPasswordResetService(PasswordResetTokenStore tokenStore,
                                       AccountCredentialsStore credentialsStore,
                                       PasswordEncoder passwordEncoder,
                                       PasswordResetSender sender,
                                       Duration tokenTtl) {
        this(tokenStore, credentialsStore, passwordEncoder, sender, tokenTtl, null);
    }

    /**
     * Full constructor.
     *
     * @param eventPublisher optional; when non-null a {@link PasswordChangedEvent} is published
     *                       after each successful password change so live sessions can be revoked
     *                       without this module depending on tenant-security
     */
    public DefaultPasswordResetService(PasswordResetTokenStore tokenStore,
                                       AccountCredentialsStore credentialsStore,
                                       PasswordEncoder passwordEncoder,
                                       PasswordResetSender sender,
                                       Duration tokenTtl,
                                       ApplicationEventPublisher eventPublisher) {
        this.tokenStore = Objects.requireNonNull(tokenStore, "tokenStore must not be null");
        this.credentialsStore = Objects.requireNonNull(credentialsStore, "credentialsStore must not be null");
        this.passwordEncoder = Objects.requireNonNull(passwordEncoder, "passwordEncoder must not be null");
        this.sender = sender;
        this.tokenTtl = Objects.requireNonNull(tokenTtl, "tokenTtl must not be null");
        if (tokenTtl.isZero() || tokenTtl.isNegative()) {
            throw new IllegalArgumentException("tokenTtl must be positive");
        }
        this.eventPublisher = eventPublisher;
    }

    // ── Request ───────────────────────────────────────────────────────────────

    @Override
    public String requestReset(String tenantId, String email) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(email, "email must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        String normalizedEmail = normalizeEmail(email);
        String rawToken = PasswordResetTokens.generateRawToken();

        // Always generate and return a token, even when the account does not exist: the caller's
        // observable result must not reveal account existence. For a missing account the token is
        // simply never persisted (or sent), so confirmReset() will reject it.
        Optional<String> encoded = TenantContext.callInPlatformScope(
                () -> credentialsStore.findEncodedPassword(tenantId, normalizedEmail));
        if (encoded == null || encoded.isEmpty()) {
            log.debug("Password reset requested for unknown account in tenant '{}'", tenantId);
            return rawToken;
        }

        String tokenHash = PasswordResetTokens.hash(rawToken);
        Instant now = Instant.now();
        PasswordResetToken token = PasswordResetToken.issue(
                tokenHash, tenantId, normalizedEmail, now, tokenTtl);
        tokenStore.replaceActiveToken(token);

        if (sender != null) {
            sender.send(tenantId, normalizedEmail, rawToken);
        }
        log.info("Password reset token issued for tenant '{}'", tenantId);
        return rawToken;
    }

    // ── Confirm ───────────────────────────────────────────────────────────────

    @Override
    public void confirmReset(String tenantId, String rawToken, String newRawPassword) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(rawToken, "rawToken must not be null");
        Objects.requireNonNull(newRawPassword, "newRawPassword must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        String tokenHash = PasswordResetTokens.hash(rawToken);
        PasswordResetToken token = tokenStore.findByHash(tokenHash)
                .orElseThrow(() -> new PasswordResetException(GENERIC_TOKEN_ERROR));

        Instant now = Instant.now();
        if (!tenantId.equals(token.getTenantId())
                || token.getUsedAt() != null
                || token.getInvalidatedAt() != null
                || token.getExpiresAt() == null
                || !token.getExpiresAt().isAfter(now)) {
            throw new PasswordResetException(GENERIC_TOKEN_ERROR);
        }

        PasswordPolicy.enforce(newRawPassword);

        Optional<String> maybeEncodedCurrent = TenantContext.callInPlatformScope(
                () -> credentialsStore.findEncodedPassword(tenantId, token.getEmail()));
        if (maybeEncodedCurrent == null || maybeEncodedCurrent.isEmpty()) {
            throw new PasswordResetException(GENERIC_TOKEN_ERROR);
        }
        String encodedCurrent = maybeEncodedCurrent.get();
        if (passwordEncoder.matches(newRawPassword, encodedCurrent)) {
            throw new PasswordResetException("New password must be different from the current password");
        }
        String encodedNew = passwordEncoder.encode(newRawPassword);

        // Consume first: single-use is a security invariant even if the credential update below
        // fails afterwards (in which case the caller must request a new token).
        if (!tokenStore.consume(tokenHash, now)) {
            throw new PasswordResetException(GENERIC_TOKEN_ERROR);
        }
        TenantContext.callInPlatformScope(() -> {
            credentialsStore.updatePassword(tenantId, token.getEmail(), encodedNew);
            return null;
        });
        publishPasswordChanged(tenantId, token.getEmail());
        log.info("Password reset completed for tenant '{}'", tenantId);
    }

    // ── Change password ───────────────────────────────────────────────────────

    @Override
    public void changePassword(String tenantId, String email,
                               String currentRawPassword, String newRawPassword) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(email, "email must not be null");
        Objects.requireNonNull(currentRawPassword, "currentRawPassword must not be null");
        Objects.requireNonNull(newRawPassword, "newRawPassword must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        String normalizedEmail = normalizeEmail(email);
        Optional<String> maybeEncodedCurrent = TenantContext.callInPlatformScope(
                () -> credentialsStore.findEncodedPassword(tenantId, normalizedEmail));
        if (maybeEncodedCurrent == null || maybeEncodedCurrent.isEmpty()) {
            throw new PasswordResetException("Current password is incorrect");
        }
        String encodedCurrent = maybeEncodedCurrent.get();
        if (!passwordEncoder.matches(currentRawPassword, encodedCurrent)) {
            throw new PasswordResetException("Current password is incorrect");
        }

        PasswordPolicy.enforce(newRawPassword);
        if (passwordEncoder.matches(newRawPassword, encodedCurrent)) {
            throw new PasswordResetException("New password must be different from the current password");
        }

        String encodedNew = passwordEncoder.encode(newRawPassword);
        TenantContext.callInPlatformScope(() -> {
            credentialsStore.updatePassword(tenantId, normalizedEmail, encodedNew);
            return null;
        });
        publishPasswordChanged(tenantId, normalizedEmail);
        log.info("Password changed for tenant '{}'", tenantId);
    }

    /**
     * Best effort: the password has already been changed, so a failing publisher (typically a
     * listener that throws) must not turn a completed password change into an error for the
     * caller. The failure is logged; the audit trail of the change itself is the credential
     * store's business, not this notification's.
     */
    private void publishPasswordChanged(String tenantId, String email) {
        if (eventPublisher == null) {
            return;
        }
        try {
            eventPublisher.publishEvent(new PasswordChangedEvent(this, tenantId, email));
        } catch (RuntimeException e) {
            log.warn("Failed to publish PasswordChangedEvent for tenant '{}'", tenantId, e);
        }
    }

    private static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }
}

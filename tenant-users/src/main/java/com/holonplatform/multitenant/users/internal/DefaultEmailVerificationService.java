package com.holonplatform.multitenant.users.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.users.EmailVerificationException;
import com.holonplatform.multitenant.users.EmailVerificationSender;
import com.holonplatform.multitenant.users.EmailVerificationService;
import com.holonplatform.multitenant.users.EmailVerificationToken;
import com.holonplatform.multitenant.users.EmailVerificationTokens;
import com.holonplatform.multitenant.users.TenantUser;
import com.holonplatform.multitenant.users.TenantUserService;
import com.holonplatform.multitenant.users.TenantUserStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Default {@link EmailVerificationService} implementation.
 *
 * <p>User lookups for {@link #requestVerification(String, String)} go through the ungated
 * {@link TenantUserDatastoreHelper} rather than {@code TenantUserService#findByEmail}: a
 * verification request is anonymous and that service method is {@code @RequiresPermission}-gated,
 * so going through it would make every anonymous request fail with PermissionDenied. Persisting
 * the verified flag still goes through the additive (and ungated)
 * {@link TenantUserService#markEmailVerified(String, String)} contract.
 */
public class DefaultEmailVerificationService implements EmailVerificationService {

    private static final Logger log = LoggerFactory.getLogger(DefaultEmailVerificationService.class);

    /** Default validity of an email-verification token. */
    public static final Duration DEFAULT_TOKEN_TTL = Duration.ofHours(24);

    private static final String GENERIC_TOKEN_ERROR = "Invalid or expired email verification token";

    private final EmailVerificationTokenDatastoreHelper tokenHelper;
    private final TenantUserDatastoreHelper userHelper;
    private final TenantUserService userService;
    private final EmailVerificationSender sender;
    private final Duration tokenTtl;

    public DefaultEmailVerificationService(EmailVerificationTokenDatastoreHelper tokenHelper,
                                           TenantUserDatastoreHelper userHelper,
                                           TenantUserService userService) {
        this(tokenHelper, userHelper, userService, null, DEFAULT_TOKEN_TTL);
    }

    public DefaultEmailVerificationService(EmailVerificationTokenDatastoreHelper tokenHelper,
                                           TenantUserDatastoreHelper userHelper,
                                           TenantUserService userService,
                                           EmailVerificationSender sender,
                                           Duration tokenTtl) {
        this.tokenHelper = Objects.requireNonNull(tokenHelper, "tokenHelper must not be null");
        this.userHelper = Objects.requireNonNull(userHelper, "userHelper must not be null");
        this.userService = Objects.requireNonNull(userService, "userService must not be null");
        this.sender = sender;
        this.tokenTtl = Objects.requireNonNull(tokenTtl, "tokenTtl must not be null");
        if (tokenTtl.isZero() || tokenTtl.isNegative()) {
            throw new IllegalArgumentException("tokenTtl must be positive");
        }
    }

    @Override
    public String requestVerification(String tenantId, String email) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(email, "email must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        String normalizedEmail = normalizeEmail(email);
        String rawToken = EmailVerificationTokens.generateRawToken();

        // Always return a token so callers cannot enumerate accounts or verification state; only
        // persist and deliver it when verification is genuinely required.
        Optional<TenantUser> user = userHelper.findByTenantIdAndEmailIgnoreCase(tenantId, normalizedEmail)
                .filter(candidate -> candidate.getStatus() != TenantUserStatus.REMOVED);
        if (user.isEmpty() || user.get().isEmailVerified()) {
            log.debug("Email verification requested for ineligible account in tenant '{}'", tenantId);
            return rawToken;
        }

        Instant now = Instant.now();
        EmailVerificationToken token = EmailVerificationToken.issue(
                EmailVerificationTokens.hash(rawToken), tenantId, normalizedEmail, now, tokenTtl);
        tokenHelper.replaceActiveToken(token);

        if (sender != null) {
            sender.send(tenantId, normalizedEmail, rawToken);
        }
        log.info("Email verification token issued for tenant '{}'", tenantId);
        return rawToken;
    }

    @Override
    public void confirmVerification(String tenantId, String rawToken) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(rawToken, "rawToken must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        String tokenHash = EmailVerificationTokens.hash(rawToken);
        EmailVerificationToken token = tokenHelper.findByHash(tokenHash)
                .orElseThrow(() -> new EmailVerificationException(GENERIC_TOKEN_ERROR));

        Instant now = Instant.now();
        if (!tenantId.equals(token.getTenantId())
                || token.getUsedAt() != null
                || token.getInvalidatedAt() != null
                || token.getExpiresAt() == null
                || !token.getExpiresAt().isAfter(now)) {
            throw new EmailVerificationException(GENERIC_TOKEN_ERROR);
        }

        // Consume first (single-use invariant); if the membership update below fails the token is
        // burned and the user has to request a new one.
        if (!tokenHelper.consume(tokenHash, now)) {
            throw new EmailVerificationException(GENERIC_TOKEN_ERROR);
        }
        userService.markEmailVerified(tenantId, token.getEmail());
        log.info("Email verification completed for tenant '{}'", tenantId);
    }

    private static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }
}

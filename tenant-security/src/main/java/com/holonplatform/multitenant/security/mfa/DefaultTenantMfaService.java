package com.holonplatform.multitenant.security.mfa;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.security.audit.CurrentActor;
import com.holonplatform.multitenant.security.audit.IdentityAuditAction;
import com.holonplatform.multitenant.security.audit.IdentityAuditPublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Default {@link TenantMfaService}.
 *
 * <p>Backup codes are generated once (shown to the user) and stored only as SHA-256 hashes. A
 * backup code is normalised by removing dashes/spaces and upper-casing before hashing, so a user
 * can type it with or without the displayed dash.
 *
 * <p>This service does not rate-limit TOTP attempts: brute-forcing a 6-digit code within a 90s
 * window is feasible without throttling. Deployments should pair step-up/login verification with
 * the framework's rate-limiting module.
 */
public class DefaultTenantMfaService implements TenantMfaService {

    private static final Logger log = LoggerFactory.getLogger(DefaultTenantMfaService.class);

    public static final String DEFAULT_ISSUER = "Holon SaaS";
    public static final int DEFAULT_BACKUP_CODE_COUNT = 10;

    private static final String BACKUP_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final int BACKUP_CODE_LENGTH = 8;

    private final TenantMfaStore store;
    private final Clock clock;
    private final IdentityAuditPublisher auditPublisher;
    private final String issuer;
    private final int digits;
    private final int periodSeconds;
    private final int allowedDriftSteps;
    private final int backupCodeCount;
    private final SecureRandom random = new SecureRandom();

    public DefaultTenantMfaService(TenantMfaStore store) {
        this(store, Clock.systemUTC(), null, DEFAULT_ISSUER,
                Totp.DEFAULT_DIGITS, Totp.DEFAULT_PERIOD_SECONDS,
                Totp.DEFAULT_ALLOWED_DRIFT_STEPS, DEFAULT_BACKUP_CODE_COUNT);
    }

    public DefaultTenantMfaService(TenantMfaStore store, Clock clock,
                                   IdentityAuditPublisher auditPublisher, String issuer,
                                   int digits, int periodSeconds, int allowedDriftSteps,
                                   int backupCodeCount) {
        this.store = Objects.requireNonNull(store, "store must not be null");
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.auditPublisher = auditPublisher;
        this.issuer = issuer != null && !issuer.isBlank() ? issuer : DEFAULT_ISSUER;
        if (digits < 4 || digits > 10) {
            throw new IllegalArgumentException("MFA digits must be between 4 and 10");
        }
        if (periodSeconds <= 0) {
            throw new IllegalArgumentException("MFA period must be positive");
        }
        if (allowedDriftSteps < 0) {
            throw new IllegalArgumentException("MFA allowed drift steps must not be negative");
        }
        if (backupCodeCount < 0) {
            throw new IllegalArgumentException("MFA backup code count must not be negative");
        }
        this.digits = digits;
        this.periodSeconds = periodSeconds;
        this.allowedDriftSteps = allowedDriftSteps;
        this.backupCodeCount = backupCodeCount;
    }

    @Override
    public MfaEnrollmentResult enroll(String tenantId, String userId, String accountName) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        String account = accountName != null && !accountName.isBlank() ? accountName : userId;
        Instant now = clock.instant();

        String secret = Totp.generateSecret();
        String otpauthUri = Totp.otpAuthUri(issuer, account, secret, digits, periodSeconds);
        List<String> backupCodes = generateBackupCodes(backupCodeCount);
        List<String> hashes = new ArrayList<>(backupCodes.size());
        for (String code : backupCodes) {
            hashes.add(hashBackupCode(code));
        }

        // Pending enrolment: not active until confirmEnrollment proves the user has the secret.
        MfaCredential credential = new MfaCredential(tenantId, userId, secret, false, true, now, null);
        store.save(credential);
        store.replaceBackupCodes(tenantId, userId, hashes);

        log.info("Started MFA enrolment for user '{}' in tenant '{}'", userId, tenantId);
        return new MfaEnrollmentResult(secret, otpauthUri, backupCodes);
    }

    @Override
    public boolean confirmEnrollment(String tenantId, String userId, String code) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        Optional<MfaCredential> found = store.find(tenantId, userId);
        if (found.isEmpty()) {
            return false;
        }
        MfaCredential credential = found.get();
        if (!Totp.verify(credential.secret(), code, clock.instant(), digits, periodSeconds, allowedDriftSteps)) {
            return false;
        }
        Instant now = clock.instant();
        store.save(credential.withConfirmed(now));
        publish(tenantId, IdentityAuditAction.MFA_CONFIRMED, userId,
                "Confirmed MFA enrolment for user " + userId);
        return true;
    }

    @Override
    public boolean verifyCode(String tenantId, String userId, String code) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        Optional<MfaCredential> found = store.find(tenantId, userId);
        if (found.isEmpty() || !found.get().isActive()) {
            return false;
        }
        return Totp.verify(found.get().secret(), code, clock.instant(),
                digits, periodSeconds, allowedDriftSteps);
    }

    @Override
    public boolean verifyBackupCode(String tenantId, String userId, String code) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        if (code == null || code.isBlank()) {
            return false;
        }
        Optional<MfaCredential> found = store.find(tenantId, userId);
        if (found.isEmpty() || !found.get().isActive()) {
            return false;
        }
        return store.consumeBackupCode(tenantId, userId, hashBackupCode(code), clock.instant());
    }

    @Override
    public boolean isMfaEnabled(String tenantId, String userId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        return store.find(tenantId, userId).map(MfaCredential::isActive).orElse(false);
    }

    @Override
    public boolean disable(String tenantId, String userId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        boolean removed = store.delete(tenantId, userId);
        if (removed) {
            publish(tenantId, IdentityAuditAction.MFA_DISABLED, userId,
                    "Disabled MFA for user " + userId);
        }
        return removed;
    }

    @Override
    public MfaRequirement getRequirement(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        MfaRequirement requirement = store.getRequirement(tenantId);
        return requirement != null ? requirement : MfaRequirement.DISABLED;
    }

    @Override
    public void setRequirement(String tenantId, MfaRequirement requirement) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(requirement, "requirement must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        MfaRequirement previous = getRequirement(tenantId);
        store.setRequirement(tenantId, requirement, clock.instant());
        publish(tenantId, IdentityAuditAction.MFA_REQUIREMENT_CHANGED, tenantId,
                "MFA requirement changed from " + previous + " to " + requirement);
    }

    @Override
    public boolean isMfaRequired(String tenantId) {
        return getRequirement(tenantId) == MfaRequirement.REQUIRED;
    }

    private List<String> generateBackupCodes(int count) {
        if (count <= 0) {
            return List.of();
        }
        Set<String> codes = new LinkedHashSet<>();
        while (codes.size() < count) {
            StringBuilder raw = new StringBuilder(BACKUP_CODE_LENGTH);
            for (int i = 0; i < BACKUP_CODE_LENGTH; i++) {
                raw.append(BACKUP_ALPHABET.charAt(random.nextInt(BACKUP_ALPHABET.length())));
            }
            String value = raw.toString();
            codes.add(value.substring(0, 4) + "-" + value.substring(4));
        }
        return List.copyOf(codes);
    }

    /** Normalises and hashes a backup code so dashes/case do not matter to the user. */
    static String hashBackupCode(String code) {
        String normalized = code.trim()
                .toUpperCase(Locale.ROOT)
                .replace("-", "")
                .replace(" ", "");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(normalized.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every Java runtime", e);
        }
    }

    private void publish(String tenantId, IdentityAuditAction action, String resourceId,
                         String description) {
        if (auditPublisher != null) {
            auditPublisher.publish(tenantId, action, CurrentActor.name(), "Mfa", resourceId, description);
        }
    }
}

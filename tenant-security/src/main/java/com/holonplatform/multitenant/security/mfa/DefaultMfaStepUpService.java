package com.holonplatform.multitenant.security.mfa;

import com.holonplatform.multitenant.TenantContext;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Default in-memory {@link MfaStepUpService}.
 *
 * <p>Grants are held in a per-JVM map: a step-up completed on one instance is not visible to
 * another. For a multi-instance deployment, provide a shared implementation of
 * {@link MfaStepUpService} (or route the sensitive operation to the same instance). The grant is
 * short-lived, so the blast radius is limited to the validity window.
 */
public class DefaultMfaStepUpService implements MfaStepUpService {

    public static final Duration DEFAULT_VALIDITY = Duration.ofMinutes(5);

    private final TenantMfaService mfaService;
    private final Clock clock;
    private final Duration validity;
    private final Map<String, Instant> grants = new ConcurrentHashMap<>();

    public DefaultMfaStepUpService(TenantMfaService mfaService) {
        this(mfaService, Clock.systemUTC(), DEFAULT_VALIDITY);
    }

    public DefaultMfaStepUpService(TenantMfaService mfaService, Clock clock, Duration validity) {
        this.mfaService = Objects.requireNonNull(mfaService, "mfaService must not be null");
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.validity = validity != null && !validity.isZero() && !validity.isNegative()
                ? validity : DEFAULT_VALIDITY;
    }

    @Override
    public boolean isStepUpValid(String tenantId, String userId, String purpose) {
        if (tenantId == null || userId == null || purpose == null) {
            return false;
        }
        String key = key(tenantId, userId, purpose);
        Instant grantedAt = grants.get(key);
        if (grantedAt == null) {
            return false;
        }
        if (!clock.instant().isBefore(grantedAt.plus(validity))) {
            grants.remove(key, grantedAt);
            return false;
        }
        return true;
    }

    @Override
    public void requireStepUp(String tenantId, String userId, String purpose) {
        if (!isStepUpValid(tenantId, userId, purpose)) {
            throw new MfaStepUpRequiredException(userId, purpose);
        }
    }

    @Override
    public boolean completeStepUp(String tenantId, String userId, String purpose, String code) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(purpose, "purpose must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        if (code == null || code.isBlank()) {
            return false;
        }
        boolean verified = mfaService.verifyCode(tenantId, userId, code)
                || mfaService.verifyBackupCode(tenantId, userId, code);
        if (!verified) {
            return false;
        }
        grants.put(key(tenantId, userId, purpose), clock.instant());
        return true;
    }

    @Override
    public void clearStepUp(String tenantId, String userId, String purpose) {
        if (tenantId == null || userId == null || purpose == null) {
            return;
        }
        grants.remove(key(tenantId, userId, purpose));
    }

    @Override
    public void clearForUser(String tenantId, String userId) {
        if (tenantId == null || userId == null) {
            return;
        }
        String prefix = tenantId + "|" + userId + "|";
        Iterator<String> it = grants.keySet().iterator();
        while (it.hasNext()) {
            if (it.next().startsWith(prefix)) {
                it.remove();
            }
        }
    }

    private static String key(String tenantId, String userId, String purpose) {
        return tenantId + "|" + userId + "|" + purpose;
    }
}

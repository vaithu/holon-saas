package com.holonplatform.multitenant.security.mfa;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Non-persistent {@link TenantMfaStore} used as a fallback when no {@code Datastore} bean exists
 * and in unit tests.
 */
public class InMemoryTenantMfaStore implements TenantMfaStore {

    private final Map<String, MfaCredential> credentials = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Instant>> backupCodes = new ConcurrentHashMap<>();
    private final Map<String, MfaRequirement> requirements = new ConcurrentHashMap<>();

    @Override
    public Optional<MfaCredential> find(String tenantId, String userId) {
        return Optional.ofNullable(credentials.get(userKey(tenantId, userId)));
    }

    @Override
    public MfaCredential save(MfaCredential credential) {
        credentials.put(userKey(credential.tenantId(), credential.userId()), credential);
        return credential;
    }

    @Override
    public boolean delete(String tenantId, String userId) {
        backupCodes.remove(userKey(tenantId, userId));
        return credentials.remove(userKey(tenantId, userId)) != null;
    }

    @Override
    public synchronized void replaceBackupCodes(String tenantId, String userId, List<String> codeHashes) {
        Map<String, Instant> codes = new LinkedHashMap<>();
        if (codeHashes != null) {
            for (String hash : codeHashes) {
                codes.put(hash, null);
            }
        }
        backupCodes.put(userKey(tenantId, userId), codes);
    }

    @Override
    public synchronized boolean consumeBackupCode(String tenantId, String userId, String codeHash,
                                                  Instant at) {
        Map<String, Instant> codes = backupCodes.get(userKey(tenantId, userId));
        if (codes == null || codeHash == null) {
            return false;
        }
        Instant usedAt = codes.get(codeHash);
        if (usedAt != null) {
            return false;
        }
        if (!codes.containsKey(codeHash)) {
            return false;
        }
        codes.put(codeHash, at != null ? at : Instant.now());
        return true;
    }

    @Override
    public synchronized int deleteBackupCodes(String tenantId, String userId) {
        Map<String, Instant> removed = backupCodes.remove(userKey(tenantId, userId));
        return removed != null ? removed.size() : 0;
    }

    @Override
    public MfaRequirement getRequirement(String tenantId) {
        return requirements.getOrDefault(tenantId, MfaRequirement.DISABLED);
    }

    @Override
    public void setRequirement(String tenantId, MfaRequirement requirement, Instant updatedAt) {
        requirements.put(tenantId, requirement != null ? requirement : MfaRequirement.DISABLED);
    }

    /** Test helper: number of unused backup codes for a user. */
    public synchronized int unusedBackupCodeCount(String tenantId, String userId) {
        Map<String, Instant> codes = backupCodes.get(userKey(tenantId, userId));
        if (codes == null) {
            return 0;
        }
        int count = 0;
        for (Instant usedAt : codes.values()) {
            if (usedAt == null) {
                count++;
            }
        }
        return count;
    }

    private static String userKey(String tenantId, String userId) {
        return tenantId + "|" + userId;
    }
}

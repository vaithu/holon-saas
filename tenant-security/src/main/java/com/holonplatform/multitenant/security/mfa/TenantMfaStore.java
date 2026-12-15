package com.holonplatform.multitenant.security.mfa;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Storage SPI for MFA enrolments, backup-code hashes and the per-tenant requirement policy.
 *
 * <p>Backup codes are stored as SHA-256 hashes and consumed (marked used) atomically by a single
 * store call, so a code cannot be replayed twice.
 */
public interface TenantMfaStore {

    Optional<MfaCredential> find(String tenantId, String userId);

    /** Inserts or updates the enrolment for ({@code tenantId}, {@code userId}). */
    MfaCredential save(MfaCredential credential);

    /** Deletes the enrolment and its backup codes; returns {@code true} if one existed. */
    boolean delete(String tenantId, String userId);

    /** Replaces all backup code hashes for a user. */
    void replaceBackupCodes(String tenantId, String userId, List<String> codeHashes);

    /**
     * Marks a matching unused backup code as used at {@code at}.
     *
     * @return {@code true} only if a matching unused code existed and was consumed
     */
    boolean consumeBackupCode(String tenantId, String userId, String codeHash, Instant at);

    /** Removes all backup codes for a user; returns the number removed. */
    int deleteBackupCodes(String tenantId, String userId);

    /** Returns the tenant's MFA requirement; defaults to {@link MfaRequirement#DISABLED}. */
    MfaRequirement getRequirement(String tenantId);

    void setRequirement(String tenantId, MfaRequirement requirement, Instant updatedAt);
}

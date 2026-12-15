package com.holonplatform.multitenant.security.mfa;

import com.holonplatform.multitenant.security.audit.CurrentActor;
import com.holonplatform.multitenant.security.mfa.internal.TenantMfaDatastoreHelper;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * {@link TenantMfaStore} backed by Holon Datastore / Hibernate.
 */
public class DatastoreTenantMfaStore implements TenantMfaStore {

    private final TenantMfaDatastoreHelper helper;

    public DatastoreTenantMfaStore(TenantMfaDatastoreHelper helper) {
        this.helper = Objects.requireNonNull(helper, "helper must not be null");
    }

    @Override
    public Optional<MfaCredential> find(String tenantId, String userId) {
        return helper.findEnrollment(tenantId, userId);
    }

    @Override
    public MfaCredential save(MfaCredential credential) {
        return helper.saveEnrollment(credential);
    }

    @Override
    public boolean delete(String tenantId, String userId) {
        helper.deleteBackupCodes(tenantId, userId);
        return helper.deleteEnrollment(tenantId, userId);
    }

    @Override
    public void replaceBackupCodes(String tenantId, String userId, List<String> codeHashes) {
        helper.replaceBackupCodes(tenantId, userId, codeHashes, Instant.now());
    }

    @Override
    public boolean consumeBackupCode(String tenantId, String userId, String codeHash, Instant at) {
        return helper.consumeBackupCode(tenantId, userId, codeHash, at);
    }

    @Override
    public int deleteBackupCodes(String tenantId, String userId) {
        return helper.deleteBackupCodes(tenantId, userId);
    }

    @Override
    public MfaRequirement getRequirement(String tenantId) {
        return helper.findRequirement(tenantId);
    }

    @Override
    public void setRequirement(String tenantId, MfaRequirement requirement, Instant updatedAt) {
        helper.setRequirement(tenantId, requirement, updatedAt, CurrentActor.name());
    }
}

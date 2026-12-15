package com.holonplatform.multitenant.security.mfa.internal;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.core.datastore.beans.BeanDatastoreHelper;
import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.multitenant.config.TenantCoreBeanPropertyFix;
import com.holonplatform.multitenant.security.mfa.MfaCredential;
import com.holonplatform.multitenant.security.mfa.MfaRequirement;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Holon Datastore helper for MFA enrolment, backup codes and tenant requirements.
 */
public class TenantMfaDatastoreHelper {

    private final BeanDatastoreHelper<TenantMfaEnrollmentEntity> enrollmentHelper;
    private final BeanDatastoreHelper<TenantMfaBackupCodeEntity> backupCodeHelper;
    private final BeanDatastoreHelper<TenantMfaSettingEntity> settingHelper;

    public TenantMfaDatastoreHelper(Datastore datastore) {
        TenantCoreBeanPropertyFix.ensureRegistered();
        this.enrollmentHelper = BeanDatastoreHelper.of(datastore, TenantMfaEnrollmentEntity.class);
        this.backupCodeHelper = BeanDatastoreHelper.of(datastore, TenantMfaBackupCodeEntity.class);
        this.settingHelper = BeanDatastoreHelper.of(datastore, TenantMfaSettingEntity.class);
    }

    // ── Enrolments ────────────────────────────────────────────────────────────

    public Optional<MfaCredential> findEnrollment(String tenantId, String userId) {
        try (Stream<TenantMfaEnrollmentEntity> results = enrollmentHelper.findTop(1,
                QueryFilter.eq(TenantMfaEnrollmentProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(TenantMfaEnrollmentProperties.USER_ID, userId)))) {
            return results.findFirst().map(TenantMfaDatastoreHelper::toCredential);
        }
    }

    public MfaCredential saveEnrollment(MfaCredential credential) {
        Optional<TenantMfaEnrollmentEntity> existing;
        try (Stream<TenantMfaEnrollmentEntity> results = enrollmentHelper.findTop(1,
                QueryFilter.eq(TenantMfaEnrollmentProperties.TENANT_ID, credential.tenantId())
                        .and(QueryFilter.eq(TenantMfaEnrollmentProperties.USER_ID, credential.userId())))) {
            existing = results.findFirst();
        }
        if (existing.isPresent()) {
            TenantMfaEnrollmentEntity entity = existing.get();
            entity.setSecret(credential.secret());
            entity.setConfirmed(credential.confirmed());
            entity.setEnabled(credential.enabled());
            entity.setCreatedAt(credential.createdAt());
            entity.setConfirmedAt(credential.confirmedAt());
            enrollmentHelper.update(entity);
            return credential;
        }
        TenantMfaEnrollmentEntity entity = new TenantMfaEnrollmentEntity();
        entity.setTenantId(credential.tenantId());
        entity.setUserId(credential.userId());
        entity.setSecret(credential.secret());
        entity.setConfirmed(credential.confirmed());
        entity.setEnabled(credential.enabled());
        entity.setCreatedAt(credential.createdAt());
        entity.setConfirmedAt(credential.confirmedAt());
        enrollmentHelper.insert(entity);
        return credential;
    }

    public boolean deleteEnrollment(String tenantId, String userId) {
        return enrollmentHelper.bulkDelete(
                QueryFilter.eq(TenantMfaEnrollmentProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(TenantMfaEnrollmentProperties.USER_ID, userId)))
                .getAffectedCount() > 0;
    }

    // ── Backup codes ──────────────────────────────────────────────────────────

    public void replaceBackupCodes(String tenantId, String userId, List<String> codeHashes,
                                  Instant createdAt) {
        deleteBackupCodes(tenantId, userId);
        if (codeHashes == null) {
            return;
        }
        for (String hash : codeHashes) {
            backupCodeHelper.insert(new TenantMfaBackupCodeEntity(tenantId, userId, hash, createdAt));
        }
    }

    public boolean consumeBackupCode(String tenantId, String userId, String codeHash, Instant at) {
        if (codeHash == null) {
            return false;
        }
        List<TenantMfaBackupCodeEntity> codes;
        try (Stream<TenantMfaBackupCodeEntity> results = backupCodeHelper.findAll(
                QueryFilter.eq(TenantMfaBackupCodeProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(TenantMfaBackupCodeProperties.USER_ID, userId)))) {
            codes = results.toList();
        }
        for (TenantMfaBackupCodeEntity code : codes) {
            if (codeHash.equals(code.getCodeHash()) && code.getUsedAt() == null) {
                code.setUsedAt(at != null ? at : Instant.now());
                backupCodeHelper.update(code);
                return true;
            }
        }
        return false;
    }

    public int deleteBackupCodes(String tenantId, String userId) {
        return (int) backupCodeHelper.bulkDelete(
                QueryFilter.eq(TenantMfaBackupCodeProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(TenantMfaBackupCodeProperties.USER_ID, userId)))
                .getAffectedCount();
    }

    // ── Requirement ───────────────────────────────────────────────────────────

    public MfaRequirement findRequirement(String tenantId) {
        try (Stream<TenantMfaSettingEntity> results = settingHelper.findTop(1,
                QueryFilter.eq(TenantMfaSettingProperties.TENANT_ID, tenantId))) {
            return results.findFirst()
                    .map(TenantMfaSettingEntity::getRequirement)
                    .orElse(MfaRequirement.DISABLED);
        }
    }

    public void setRequirement(String tenantId, MfaRequirement requirement, Instant updatedAt,
                               String updatedBy) {
        Optional<TenantMfaSettingEntity> existing;
        try (Stream<TenantMfaSettingEntity> results = settingHelper.findTop(1,
                QueryFilter.eq(TenantMfaSettingProperties.TENANT_ID, tenantId))) {
            existing = results.findFirst();
        }
        if (existing.isPresent()) {
            TenantMfaSettingEntity entity = existing.get();
            entity.setRequirement(requirement);
            entity.setUpdatedAt(updatedAt);
            entity.setUpdatedBy(updatedBy);
            settingHelper.update(entity);
            return;
        }
        settingHelper.insert(new TenantMfaSettingEntity(tenantId, requirement, updatedAt, updatedBy));
    }

    private static MfaCredential toCredential(TenantMfaEnrollmentEntity entity) {
        return new MfaCredential(entity.getTenantId(), entity.getUserId(), entity.getSecret(),
                entity.isConfirmed(), entity.isEnabled(), entity.getCreatedAt(),
                entity.getConfirmedAt());
    }
}

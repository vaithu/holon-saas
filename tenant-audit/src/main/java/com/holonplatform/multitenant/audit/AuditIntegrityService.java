package com.holonplatform.multitenant.audit;

/**
 * Verifies the tamper-evidence hash chain of the tenant audit log.
 *
 * <h2>Scope of the proof</h2>
 * <p>Verification proves that the rows presently in the table have not been altered and that
 * they form an unbroken chain. It cannot by itself prove that the oldest entry was not
 * deleted: retention pruning legitimately removes a prefix. Callers that need that guarantee
 * use {@link #verify(String, String)} with the start hash captured from an earlier export
 * (see {@link AuditExportService}).
 *
 * <h2>Partial erasure</h2>
 * <p>GDPR erasure of individual subjects ({@link AuditErasureService}) removes rows from the
 * middle of the chain, which deliberately breaks the links of the surviving successors — the
 * subsequent verification reports those entries. That is the expected, visible signature of
 * an authorised erasure; full-tenant erasure leaves an empty chain.
 *
 * @since 1.1.0
 */
public interface AuditIntegrityService {

    /**
     * Verifies the chain of the given tenant. The first hashed entry may carry any
     * {@code previousHash} (its predecessor may have been pruned by retention).
     *
     * @param tenantId the tenant; must not be null
     * @return the verification result; never null
     */
    default AuditIntegrityVerification verify(String tenantId) {
        return verify(tenantId, null);
    }

    /**
     * Verifies the chain and additionally requires the first hashed entry's
     * {@code previousHash} to equal {@code expectedStartPreviousHash}.
     *
     * @param tenantId                  the tenant; must not be null
     * @param expectedStartPreviousHash the expected anchor ({@link AuditHashChain#GENESIS} for
     *                                  an unpruned log, or the last hash of the exported prefix
     *                                  for a pruned one); {@code null} disables the anchor check
     * @return the verification result; never null
     */
    AuditIntegrityVerification verify(String tenantId, String expectedStartPreviousHash);
}

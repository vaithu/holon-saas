package com.holonplatform.multitenant.audit.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.audit.AuditEntry;
import com.holonplatform.multitenant.audit.AuditHashChain;
import com.holonplatform.multitenant.audit.AuditIntegrityService;
import com.holonplatform.multitenant.audit.AuditIntegrityVerification;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;

/**
 * Default {@link AuditIntegrityService}: walks a tenant's entries in id order and verifies the
 * hash chain.
 *
 * <p>Reads are paged (500 entries per query) so verification of a large audit table is bounded
 * in memory. The whole walk runs in one read-only transaction, so an entry inserted concurrently
 * cannot appear between pages with a fencepost gap; entries inserted after the transaction
 * started are simply not part of this verification run.
 *
 * <p>Legacy rows written before hash-chaining have no {@code entryHash}. They are counted as
 * {@code unhashedEntries} and make the result invalid: an unverified row is not evidence of
 * tampering, but it is also not proof of integrity, and this API fails closed on it. The
 * reason text tells the caller exactly how many such rows there are.
 *
 * @since 1.1.0
 */
public class DatabaseAuditIntegrityService implements AuditIntegrityService {

    private static final int PAGE_SIZE = 500;

    private final AuditEntryDatastoreHelper datastoreHelper;

    public DatabaseAuditIntegrityService(AuditEntryDatastoreHelper datastoreHelper) {
        this.datastoreHelper = Objects.requireNonNull(datastoreHelper, "datastoreHelper must not be null");
    }

    @Override
    @Transactional(readOnly = true)
    @RequiresPermission({"AUDIT_VIEW", "ADMIN"})
    public AuditIntegrityVerification verify(String tenantId) {
        return doVerify(tenantId, null);
    }

    @Override
    @Transactional(readOnly = true)
    @RequiresPermission({"AUDIT_VIEW", "ADMIN"})
    public AuditIntegrityVerification verify(String tenantId, String expectedStartPreviousHash) {
        return doVerify(tenantId, expectedStartPreviousHash);
    }

    private AuditIntegrityVerification doVerify(String tenantId, String expectedStartPreviousHash) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        long scanned = 0L;
        long hashed = 0L;
        long unhashed = 0L;
        boolean firstHashed = true;
        String previousHash = null;
        String chainStartPreviousHash = null;
        int offset = 0;

        while (true) {
            List<AuditEntry> page = datastoreHelper.findPageForVerification(tenantId, offset, PAGE_SIZE);
            if (page.isEmpty()) {
                break;
            }
            for (AuditEntry entry : page) {
                scanned++;
                if (entry.getEntryHash() == null) {
                    // Pre-hash-chain row: cannot be verified, but it does not break the links
                    // of the hashed entries that follow it.
                    unhashed++;
                    continue;
                }
                if (firstHashed) {
                    chainStartPreviousHash = entry.getPreviousHash();
                    firstHashed = false;
                    if (expectedStartPreviousHash != null
                            && !expectedStartPreviousHash.equals(chainStartPreviousHash)) {
                        return AuditIntegrityVerification.broken(scanned, hashed + 1, unhashed,
                                entry.getId(),
                                "Chain starts with previousHash '" + chainStartPreviousHash
                                        + "' but '" + expectedStartPreviousHash + "' was expected",
                                chainStartPreviousHash);
                    }
                } else if (!Objects.equals(previousHash, entry.getPreviousHash())) {
                    return AuditIntegrityVerification.broken(scanned, hashed + 1, unhashed,
                            entry.getId(),
                            "Broken chain link: entry claims previousHash '" + entry.getPreviousHash()
                                    + "' but its predecessor's entryHash is '" + previousHash + "'",
                            chainStartPreviousHash);
                }
                if (!AuditHashChain.matches(entry)) {
                    return AuditIntegrityVerification.broken(scanned, hashed + 1, unhashed,
                            entry.getId(),
                            "Entry hash does not match its contents — the row was modified after it was written",
                            chainStartPreviousHash);
                }
                hashed++;
                previousHash = entry.getEntryHash();
            }
            if (page.size() < PAGE_SIZE) {
                break;
            }
            offset += page.size();
        }

        if (unhashed > 0) {
            return AuditIntegrityVerification.broken(scanned, hashed, unhashed, null,
                    unhashed + " audit entr" + (unhashed == 1 ? "y predates" : "ies predate")
                            + " hash-chaining and carry no entryHash; they cannot be verified",
                    chainStartPreviousHash);
        }
        if (hashed == 0L) {
            return AuditIntegrityVerification.empty();
        }
        return AuditIntegrityVerification.valid(scanned, hashed, chainStartPreviousHash);
    }
}

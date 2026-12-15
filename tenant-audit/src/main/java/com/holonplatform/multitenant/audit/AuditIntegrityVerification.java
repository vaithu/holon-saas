package com.holonplatform.multitenant.audit;

/**
 * Outcome of verifying a tenant's audit hash chain.
 *
 * @param valid                    {@code true} when every entry is hashed, every hash matches
 *                                 its contents and every link matches its predecessor
 * @param entriesScanned           how many entries were read
 * @param hashedEntries            how many carried a hash and were verified
 * @param unhashedEntries          how many predate hash-chaining (no {@code entryHash})
 * @param firstInvalidEntryId      id of the first broken entry, or {@code null} when none is
 *                                 broken (also {@code null} when the only problem is unhashed
 *                                 legacy rows)
 * @param reason                   human-readable explanation, or {@code null} when valid
 * @param chainStartPreviousHash   {@code previousHash} of the first hashed entry — equals
 *                                 {@link AuditHashChain#GENESIS} for an unchained-prefix log, or
 *                                 the hash of the last pruned/erased predecessor
 * @since 1.1.0
 */
public record AuditIntegrityVerification(
        boolean valid,
        long entriesScanned,
        long hashedEntries,
        long unhashedEntries,
        Long firstInvalidEntryId,
        String reason,
        String chainStartPreviousHash) {

    /** An empty log: trivially valid. */
    public static AuditIntegrityVerification empty() {
        return new AuditIntegrityVerification(true, 0L, 0L, 0L, null, null, null);
    }

    /** A fully valid verification. */
    public static AuditIntegrityVerification valid(long entriesScanned, long hashedEntries,
                                                  String chainStartPreviousHash) {
        return new AuditIntegrityVerification(true, entriesScanned, hashedEntries, 0L,
                null, null, chainStartPreviousHash);
    }

    /** A verification that found a broken hash or chain link. */
    public static AuditIntegrityVerification broken(long entriesScanned, long hashedEntries,
                                                   long unhashedEntries, Long entryId,
                                                   String reason, String chainStartPreviousHash) {
        return new AuditIntegrityVerification(false, entriesScanned, hashedEntries, unhashedEntries,
                entryId, reason, chainStartPreviousHash);
    }
}

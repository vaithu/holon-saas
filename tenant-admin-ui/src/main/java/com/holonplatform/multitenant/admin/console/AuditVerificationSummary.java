package com.holonplatform.multitenant.admin.console;

/**
 * The outcome of verifying a tenant's audit hash chain.
 *
 * <p>Verification proves that the rows present have not been altered and form an unbroken chain. It
 * cannot prove that the oldest entry was not removed: retention pruning legitimately drops a
 * prefix. An operator who needs that guarantee compares {@code chainStartPreviousHash} with the
 * anchor of an earlier export.
 *
 * @param valid                  whether every entry is hashed, every hash matches and every link
 *                               matches its predecessor
 * @param entriesScanned         how many entries were read
 * @param hashedEntries          how many carried a hash and were verified
 * @param unhashedEntries        how many predate hash-chaining
 * @param firstInvalidEntryId    the first broken entry, or null when none is broken
 * @param reason                 why the chain is not valid, or null when it is
 * @param chainStartPreviousHash the {@code previousHash} of the first hashed entry
 */
public record AuditVerificationSummary(boolean valid, long entriesScanned, long hashedEntries,
		long unhashedEntries, Long firstInvalidEntryId, String reason, String chainStartPreviousHash) {
}

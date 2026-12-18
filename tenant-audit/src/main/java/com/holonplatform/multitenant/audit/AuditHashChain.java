package com.holonplatform.multitenant.audit;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;

/**
 * Hash-chain primitives for the tenant audit log.
 *
 * <h2>What is hashed</h2>
 * <p>Each entry's {@code entryHash} is SHA-256 over its canonical fields plus the previous
 * entry's {@code entryHash}. Editing, deleting or inserting a row therefore breaks every link
 * after it; {@link AuditIntegrityService} walks the chain and reports the first broken entry.
 *
 * <p>The id is deliberately <em>not</em> part of the hash: the id is assigned by the database
 * after the insert while the hash must be known before it. Fields are length-prefixed (and
 * null-tagged) so no combination of delimiters inside a description can make two different
 * entries hash the same.
 *
 * <h2>Timestamp precision</h2>
 * <p>{@link #computeHash(AuditEntry, String)} truncates {@code createdAt} to milliseconds
 * before hashing. JDBC timestamp precision differs between databases (and between H2 and
 * PostgreSQL in particular); hashing sub-millisecond digits that the driver may round would
 * make every entry look tampered after a round-trip. Millisecond resolution is supported by
 * every supported dialect.
 *
 * <h2>Concurrency</h2>
 * <p>The chain is per tenant. Reading a head and inserting without coordination lets two
 * concurrent writers read the same predecessor and fork the chain, which the verifier reports as
 * a broken link (a fork is indistinguishable from tampering). {@code DatabaseTenantAuditService}
 * therefore serialises writes through a per-tenant chain head row
 * ({@code tenant_audit_chain_head}): the writer locks the head ({@code SELECT ... FOR UPDATE}),
 * computes the entry hash from it, inserts the entry and advances the head, all in the same
 * transaction.
 *
 * @since 1.1.0
 */
public final class AuditHashChain {

	/** Previous-hash value of the first chained entry for a tenant. */
	public static final String GENESIS = "GENESIS";

	/** Version tag mixed into the digest so a future canonical-format change is explicit. */
	private static final String FORMAT_VERSION = "1";

	private AuditHashChain() {
	}

	/**
	 * Computes the hash of {@code entry} using the entry's own {@code previousHash}
	 * (or {@link #GENESIS} when it is null).
	 */
	public static String computeHash(AuditEntry entry) {
		String previous = entry.getPreviousHash() != null ? entry.getPreviousHash() : GENESIS;
		return computeHash(entry, previous);
	}

	/**
	 * Computes the hash of {@code entry} chained on {@code previousHash}.
	 *
	 * @param entry        the entry whose fields are hashed; must not be null
	 * @param previousHash the preceding entry's hash, or {@link #GENESIS}; null is treated as
	 *                     {@link #GENESIS}
	 * @return lowercase hex SHA-256
	 */
	public static String computeHash(AuditEntry entry, String previousHash) {
		MessageDigest digest;
		try {
			digest = MessageDigest.getInstance("SHA-256");
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 is required by every Java runtime", e);
		}
		update(digest, FORMAT_VERSION);
		update(digest, previousHash != null ? previousHash : GENESIS);
		update(digest, entry.getTenantId());
		update(digest, entry.getAction() != null ? entry.getAction().name() : null);
		update(digest, entry.getActor());
		update(digest, entry.getResourceType());
		update(digest, entry.getResourceId());
		update(digest, entry.getDescription());
		update(digest, entry.getIpAddress());
		update(digest, entry.getSeverity() != null ? entry.getSeverity().name() : null);
		Instant createdAt = entry.getCreatedAt();
		update(digest, createdAt != null ? createdAt.truncatedTo(ChronoUnit.MILLIS).toString() : null);
		return HexFormat.of().formatHex(digest.digest());
	}

	/**
	 * Recomputes the entry's hash and compares it with the stored {@code entryHash}.
	 *
	 * @param entry the entry to check; must not be null
	 * @return {@code true} only when the entry has a stored hash and it matches its contents
	 */
	public static boolean matches(AuditEntry entry) {
		String stored = entry.getEntryHash();
		if (stored == null) {
			return false;
		}
		String expected = computeHash(entry);
		return MessageDigest.isEqual(
				stored.getBytes(StandardCharsets.UTF_8),
				expected.getBytes(StandardCharsets.UTF_8));
	}

	/**
	 * Absorb one field into the digest: a null tag plus length-prefixed UTF-8 bytes. The length
	 * prefix makes the encoding injective regardless of field contents.
	 */
	private static void update(MessageDigest digest, String value) {
		if (value == null) {
			digest.update((byte) 0);
			return;
		}
		digest.update((byte) 1);
		byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
		digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
		digest.update(bytes);
	}
}

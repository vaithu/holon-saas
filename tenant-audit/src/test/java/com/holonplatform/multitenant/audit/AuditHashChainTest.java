package com.holonplatform.multitenant.audit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for {@link AuditHashChain}: determinism, chaining and tamper detection.
 */
class AuditHashChainTest {

    private static AuditEntry entry() {
        return AuditEntry.builder("acme", AuditAction.LOGIN)
                .actor("alice")
                .resourceType("user")
                .resourceId("alice")
                .description("signed in")
                .ipAddress("10.0.0.1")
                .severity(AuditSeverity.INFO)
                .build();
    }

    @Test
    @DisplayName("hash is deterministic for the same entry and previous hash")
    void hash_isDeterministic() {
        AuditEntry entry = entry();
        entry.setCreatedAt(entry.getCreatedAt().truncatedTo(java.time.temporal.ChronoUnit.MILLIS));

        String first = AuditHashChain.computeHash(entry, AuditHashChain.GENESIS);
        String second = AuditHashChain.computeHash(entry, AuditHashChain.GENESIS);

        assertThat(first).isEqualTo(second).hasSize(64);
    }

    @Test
    @DisplayName("the previous hash participates in the hash, so a chain is order-dependent")
    void previousHash_isPartOfTheHash() {
        AuditEntry entry = entry();
        entry.setCreatedAt(entry.getCreatedAt().truncatedTo(java.time.temporal.ChronoUnit.MILLIS));

        String withGenesis = AuditHashChain.computeHash(entry, AuditHashChain.GENESIS);
        String withOther = AuditHashChain.computeHash(entry, "some-other-hash");

        assertThat(withGenesis).isNotEqualTo(withOther);
    }

    @Test
    @DisplayName("one-argument computeHash links to GENESIS")
    void computeHash_withoutPrevious_usesGenesis() {
        AuditEntry entry = entry();
        entry.setPreviousHash(AuditHashChain.GENESIS);
        entry.setCreatedAt(entry.getCreatedAt().truncatedTo(java.time.temporal.ChronoUnit.MILLIS));

        assertThat(AuditHashChain.computeHash(entry))
                .isEqualTo(AuditHashChain.computeHash(entry, AuditHashChain.GENESIS));
    }

    @Test
    @DisplayName("the entity id is excluded, so a pre-insert hash still matches after the id is assigned")
    void id_isNotPartOfTheHash() {
        AuditEntry entry = entry();
        entry.setCreatedAt(entry.getCreatedAt().truncatedTo(java.time.temporal.ChronoUnit.MILLIS));
        entry.setPreviousHash(AuditHashChain.GENESIS);
        String beforeInsert = AuditHashChain.computeHash(entry, AuditHashChain.GENESIS);
        entry.setEntryHash(beforeInsert);

        entry.setId(42L);

        assertThat(AuditHashChain.matches(entry)).isTrue();
    }

    @Test
    @DisplayName("modifying a recorded field after hashing is detected")
    void tampering_isDetected() {
        AuditEntry entry = entry();
        entry.setCreatedAt(entry.getCreatedAt().truncatedTo(java.time.temporal.ChronoUnit.MILLIS));
        entry.setPreviousHash(AuditHashChain.GENESIS);
        entry.setEntryHash(AuditHashChain.computeHash(entry, AuditHashChain.GENESIS));
        assertThat(AuditHashChain.matches(entry)).isTrue();

        entry.setDescription("something else entirely");

        assertThat(AuditHashChain.matches(entry)).isFalse();
    }

    @Test
    @DisplayName("an entry without a hash never matches")
    void entryWithoutHash_doesNotMatch() {
        AuditEntry entry = entry();
        assertThat(AuditHashChain.matches(entry)).isFalse();
    }
}

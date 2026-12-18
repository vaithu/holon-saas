package com.holonplatform.multitenant.audit.internal;

import com.holonplatform.multitenant.audit.AuditAction;
import com.holonplatform.multitenant.audit.AuditEntry;
import com.holonplatform.multitenant.audit.AuditHashChain;
import com.holonplatform.multitenant.audit.AuditIntegrityVerification;
import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link DatabaseAuditIntegrityService} — chain verification over a mocked
 * datastore helper.
 */
class DatabaseAuditIntegrityServiceTest {

    private static final String TENANT = "acme";

    private final AuditEntryDatastoreHelper helper = mock(AuditEntryDatastoreHelper.class);
    private final DatabaseAuditIntegrityService service = new DatabaseAuditIntegrityService(helper);

    @BeforeEach
    void bindTenantContext() {
        TenantContext.set(TenantDetails.builder(TENANT)
                .plan(TenantPlan.FREE).status(TenantStatus.ACTIVE).build());
    }

    @AfterEach
    void clearTenantContext() {
        TenantContext.clear();
    }

    private static AuditEntry hashed(long id, String description, String previousHash) {
        AuditEntry entry = AuditEntry.builder(TENANT, AuditAction.LOGIN)
                .actor("alice")
                .description(description)
                .build();
        entry.setId(id);
        entry.setCreatedAt(entry.getCreatedAt().truncatedTo(java.time.temporal.ChronoUnit.MILLIS));
        entry.setPreviousHash(previousHash);
        entry.setEntryHash(AuditHashChain.computeHash(entry, previousHash));
        return entry;
    }

    private void page(List<AuditEntry> entries) {
        // The service pages by 500; a short page ends the scan.
        when(helper.findPageForVerification(TENANT, 0, 500)).thenReturn(entries);
    }

    @Test
    @DisplayName("an intact chain verifies as valid and reports where it starts")
    void intactChain_isValid() {
        AuditEntry first = hashed(1L, "first", AuditHashChain.GENESIS);
        AuditEntry second = hashed(2L, "second", first.getEntryHash());
        page(List.of(first, second));

        AuditIntegrityVerification result = service.verify(TENANT);

        assertThat(result.valid()).isTrue();
        assertThat(result.entriesScanned()).isEqualTo(2L);
        assertThat(result.hashedEntries()).isEqualTo(2L);
        assertThat(result.unhashedEntries()).isZero();
        assertThat(result.chainStartPreviousHash()).isEqualTo(AuditHashChain.GENESIS);
        assertThat(result.firstInvalidEntryId()).isNull();
    }

    @Test
    @DisplayName("a row modified after it was written breaks verification and names the row")
    void tamperedRow_isReported() {
        AuditEntry first = hashed(1L, "first", AuditHashChain.GENESIS);
        AuditEntry second = hashed(2L, "second", first.getEntryHash());
        second.setDescription("rewritten history");
        page(List.of(first, second));

        AuditIntegrityVerification result = service.verify(TENANT);

        assertThat(result.valid()).isFalse();
        assertThat(result.firstInvalidEntryId()).isEqualTo(2L);
        assertThat(result.reason()).contains("does not match its contents");
    }

    @Test
    @DisplayName("a deleted predecessor shows up as a broken link")
    void removedPredecessor_breaksTheChain() {
        AuditEntry first = hashed(1L, "first", AuditHashChain.GENESIS);
        // A middle row was erased; the next row still points at the erased hash.
        AuditEntry third = hashed(3L, "third", "hash-of-a-row-that-is-gone");
        page(List.of(first, third));

        AuditIntegrityVerification result = service.verify(TENANT);

        assertThat(result.valid()).isFalse();
        assertThat(result.firstInvalidEntryId()).isEqualTo(3L);
        assertThat(result.reason()).contains("Broken chain link");
    }

    @Test
    @DisplayName("legacy rows without a hash make the log unverifiable (fail closed) but keep the chain")
    void unhashedLegacyRows_failClosed() {
        AuditEntry legacy = AuditEntry.builder(TENANT, AuditAction.LOGIN).actor("alice").build();
        legacy.setId(1L);
        AuditEntry hashed = hashed(2L, "second", AuditHashChain.GENESIS);
        page(List.of(legacy, hashed));

        AuditIntegrityVerification result = service.verify(TENANT);

        assertThat(result.valid()).isFalse();
        assertThat(result.unhashedEntries()).isEqualTo(1L);
        assertThat(result.hashedEntries()).isEqualTo(1L);
        assertThat(result.firstInvalidEntryId()).isNull();
        assertThat(result.reason()).contains("predate");
    }

    @Test
    @DisplayName("an empty log is trivially valid")
    void emptyLog_isValid() {
        page(List.of());

        AuditIntegrityVerification result = service.verify(TENANT);

        assertThat(result.valid()).isTrue();
        assertThat(result.entriesScanned()).isZero();
    }

    @Test
    @DisplayName("an expected start hash anchors verification to a previously exported chain start")
    void expectedStartHash_isChecked() {
        AuditEntry first = hashed(1L, "first", AuditHashChain.GENESIS);
        page(List.of(first));

        assertThat(service.verify(TENANT, AuditHashChain.GENESIS).valid()).isTrue();
        AuditIntegrityVerification mismatch = service.verify(TENANT, "another-start-hash");
        assertThat(mismatch.valid()).isFalse();
        assertThat(mismatch.reason()).contains("was expected");
    }
}

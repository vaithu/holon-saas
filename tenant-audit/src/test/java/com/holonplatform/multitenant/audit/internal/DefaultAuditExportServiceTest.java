package com.holonplatform.multitenant.audit.internal;

import com.holonplatform.multitenant.audit.AuditAction;
import com.holonplatform.multitenant.audit.AuditEntry;
import com.holonplatform.multitenant.audit.AuditExportFormat;
import com.holonplatform.multitenant.audit.AuditHashChain;
import com.holonplatform.multitenant.audit.AuditSeverity;
import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.audit.TenantAuditService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link DefaultAuditExportService}: paging through the audit service and the two
 * portable output formats.
 */
class DefaultAuditExportServiceTest {

    private static final String TENANT = "acme";

    private final TenantAuditService auditService = mock(TenantAuditService.class);

    /**
     * The export path is tenant-scoped and refuses a caller-supplied tenant id when nothing is
     * bound to the thread, so each test binds the tenant it exports.
     */
    @BeforeEach
    void bindTenant() {
        TenantContext.set(TenantDetails.builder(TENANT).build());
    }

    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    private static AuditEntry entry(long id, String description) {
        AuditEntry entry = AuditEntry.builder(TENANT, AuditAction.DATA_EXPORTED)
                .actor("alice")
                .resourceType("report")
                .resourceId("r-" + id)
                .description(description)
                .ipAddress("10.0.0.1")
                .severity(AuditSeverity.INFO)
                .build();
        entry.setId(id);
        entry.setPreviousHash(AuditHashChain.GENESIS);
        entry.setEntryHash("hash-" + id);
        return entry;
    }

    @Test
    @DisplayName("JSONL writes one JSON object per line, paging until the service runs out")
    void jsonl_isPagedAndOneObjectPerLine() {
        DefaultAuditExportService service = new DefaultAuditExportService(auditService, 2);
        when(auditService.findByTenant(TENANT, 0, 2))
                .thenReturn(List.of(entry(1L, "first"), entry(2L, "second, with comma")));
        when(auditService.findByTenant(TENANT, 2, 2)).thenReturn(List.of());

        String exported = service.exportToString(TENANT, AuditExportFormat.JSONL);

        String[] lines = exported.split("\n");
        assertThat(lines).hasSize(2);
        assertThat(lines[0]).contains("\"actor\":\"alice\"", "\"action\":\"DATA_EXPORTED\"");
        assertThat(lines[1]).contains("second, with comma");
    }

    @Test
    @DisplayName("CSV writes the header even for an empty log and escapes RFC 4180 fields")
    void csv_hasHeaderAndRfc4180Escaping() {
        DefaultAuditExportService service = new DefaultAuditExportService(auditService, 2);
        when(auditService.findByTenant(TENANT, 0, 2))
                .thenReturn(List.of(entry(1L, "quoted \"value\", with comma")));
        when(auditService.findByTenant(TENANT, 2, 2)).thenReturn(List.of());

        String exported = service.exportToString(TENANT, AuditExportFormat.CSV);

        String[] lines = exported.split("\n");
        assertThat(lines[0]).isEqualTo(
                "id,tenantId,action,actor,resourceType,resourceId,description,ipAddress,severity,"
                        + "createdAt,previousHash,entryHash");
        assertThat(lines[1]).contains("\"quoted \"\"value\"\", with comma\"");
        assertThat(lines[1]).startsWith("1,acme,DATA_EXPORTED,alice,report,r-1,");
    }

    @Test
    @DisplayName("an empty log produces only the CSV header")
    void csv_emptyLog_hasHeaderOnly() {
        DefaultAuditExportService service = new DefaultAuditExportService(auditService, 10);
        when(auditService.findByTenant(TENANT, 0, 10)).thenReturn(List.of());

        String exported = service.exportToString(TENANT, AuditExportFormat.CSV);

        assertThat(exported.split("\n")).hasSize(1);
    }
}

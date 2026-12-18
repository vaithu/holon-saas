package com.holonplatform.multitenant.audit.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.audit.AuditAction;
import com.holonplatform.multitenant.audit.AuditEntry;
import com.holonplatform.multitenant.audit.AuditSeverity;
import com.holonplatform.multitenant.audit.TenantAuditService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link DefaultAuditErasureService}: real bulk deletion plus the audit marker
 * that keeps the deletion itself accountable.
 */
class DefaultAuditErasureServiceTest {

    private static final String TENANT = "acme";

    private final AuditEntryDatastoreHelper helper = mock(AuditEntryDatastoreHelper.class);
    private final TenantAuditService auditService = mock(TenantAuditService.class);
    private final DefaultAuditErasureService service = new DefaultAuditErasureService(helper, auditService);

    @BeforeEach
    void bindTenantContext() {
        TenantContext.set(TenantDetails.builder(TENANT)
                .plan(TenantPlan.FREE).status(TenantStatus.ACTIVE).build());
    }

    @AfterEach
    void clearTenantContext() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("eraseActor deletes every matching row and audits the deletion")
    void eraseActor_deletesAndWritesMarker() {
        when(helper.deleteByTenantIdAndActor(TENANT, "alice")).thenReturn(7L);

        long deleted = service.eraseActor(TENANT, "alice");

        assertThat(deleted).isEqualTo(7L);
        verify(helper).deleteByTenantIdAndActor(TENANT, "alice");

        ArgumentCaptor<AuditEntry> marker = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditService).log(marker.capture());
        assertThat(marker.getValue().getAction()).isEqualTo(AuditAction.DATA_DELETED);
        assertThat(marker.getValue().getSeverity()).isEqualTo(AuditSeverity.CRITICAL);
        assertThat(marker.getValue().getActor())
                .isEqualTo(DefaultAuditErasureService.ERASURE_MARKER_ACTOR);
        assertThat(marker.getValue().getDescription())
                .contains("7").contains("alice");
    }

    @Test
    @DisplayName("eraseResource deletes every matching row and audits the deletion")
    void eraseResource_deletesAndWritesMarker() {
        when(helper.deleteByTenantIdAndResource(TENANT, "report", "r-1")).thenReturn(2L);

        long deleted = service.eraseResource(TENANT, "report", "r-1");

        assertThat(deleted).isEqualTo(2L);
        verify(helper).deleteByTenantIdAndResource(TENANT, "report", "r-1");
        verify(auditService).log(any(AuditEntry.class));
    }

    @Test
    @DisplayName("eraseAll deletes everything and writes no marker, so the log really ends empty")
    void eraseAll_writesNoMarker() {
        when(helper.deleteByTenantId(TENANT)).thenReturn(5L);

        long deleted = service.eraseAll(TENANT);

        assertThat(deleted).isEqualTo(5L);
        verify(helper).deleteByTenantId(TENANT);
        verify(auditService, never()).log(any(AuditEntry.class));
    }

    @Test
    @DisplayName("a blank actor is rejected before anything is deleted")
    void eraseActor_blankActor_isRejected() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.eraseActor(TENANT, "  "))
                .isInstanceOf(IllegalArgumentException.class);
        verify(helper, never()).deleteByTenantIdAndActor(any(), any());
    }
}

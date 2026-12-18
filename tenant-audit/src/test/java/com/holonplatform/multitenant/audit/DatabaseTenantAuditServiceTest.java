package com.holonplatform.multitenant.audit;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.audit.internal.AuditEntryDatastoreHelper;
import com.holonplatform.multitenant.audit.internal.DatabaseTenantAuditService;
import com.holonplatform.multitenant.exception.TenantMismatchException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link DatabaseTenantAuditService}.
 */
class DatabaseTenantAuditServiceTest {

    private final AuditEntryDatastoreHelper helper = mock(AuditEntryDatastoreHelper.class);
    private final DatabaseTenantAuditService service = new DatabaseTenantAuditService(helper);

    @BeforeEach
    void bindTenantContext() {
        TenantContext.set(TenantDetails.builder("acme")
                .plan(TenantPlan.FREE).status(TenantStatus.ACTIVE).build());
    }

    @AfterEach
    void clearTenantContext() {
        TenantContext.clear();
    }

    // ── Recording ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("log joins the caller's transaction (so a rollback does not leave a success entry)")
    void log_usesRequiredPropagation() throws Exception {
        Method log = DatabaseTenantAuditService.class.getMethod("log", AuditEntry.class);
        Transactional tx = log.getAnnotation(Transactional.class);

        assertThat(tx).isNotNull();
        assertThat(tx.propagation()).isIn(Propagation.REQUIRED, Propagation.SUPPORTS);
    }

    @Test
    @DisplayName("logFailure runs in its own transaction so it survives the rollback it documents")
    void logFailure_usesRequiresNew() throws Exception {
        Method logFailure = DatabaseTenantAuditService.class.getMethod("logFailure", AuditEntry.class);
        Transactional tx = logFailure.getAnnotation(Transactional.class);

        assertThat(tx).isNotNull();
        assertThat(tx.propagation()).isEqualTo(Propagation.REQUIRES_NEW);
    }

    @Test
    @DisplayName("log stamps a missing createdAt and inserts the entry")
    void log_stampsCreatedAtAndInserts() {
        AuditEntry entry = new AuditEntry();
        entry.setTenantId("acme");
        entry.setAction(AuditAction.UPDATE);
        entry.setActor("alice");
        entry.setSeverity(AuditSeverity.INFO);

        service.log(entry);

        assertThat(entry.getCreatedAt()).isNotNull();
        verify(helper).save(entry);
    }

    @Test
    @DisplayName("logFailure writes through the same insert path")
    void logFailure_writes() {
        AuditEntry entry = AuditEntry.builder("acme", AuditAction.LOGIN_FAILED).actor("bob").build();

        service.logFailure(entry);

        verify(helper).save(entry);
    }

    // ── Query: pagination happens in the query ────────────────────────────────

    @Test
    @DisplayName("findByTenant delegates offset/limit to the datastore query")
    void findByTenant_paginatesInQuery() {
        when(helper.findByTenantIdOrderByCreatedAtDesc("acme", 20, 10)).thenReturn(List.of());

        assertThat(service.findByTenant("acme", 20, 10)).isEmpty();

        verify(helper).findByTenantIdOrderByCreatedAtDesc("acme", 20, 10);
        verify(helper, never()).findByTenantIdOrderByCreatedAtDesc(anyString());
    }

    @Test
    @DisplayName("findByTenantAndAction delegates offset/limit to the datastore query")
    void findByTenantAndAction_paginatesInQuery() {
        when(helper.findByTenantIdAndAction("acme", AuditAction.LOGIN, 5, 25)).thenReturn(List.of());

        assertThat(service.findByTenantAndAction("acme", AuditAction.LOGIN, 5, 25)).isEmpty();

        verify(helper).findByTenantIdAndAction("acme", AuditAction.LOGIN, 5, 25);
        verify(helper, never()).findByTenantIdAndAction(anyString(), any(AuditAction.class));
    }

    @Test
    @DisplayName("findByTenantAndSeverity delegates offset/limit to the datastore query")
    void findByTenantAndSeverity_paginatesInQuery() {
        when(helper.findByTenantIdAndSeverity("acme", AuditSeverity.CRITICAL, 0, 50)).thenReturn(List.of());

        assertThat(service.findByTenantAndSeverity("acme", AuditSeverity.CRITICAL, 0, 50)).isEmpty();

        verify(helper).findByTenantIdAndSeverity("acme", AuditSeverity.CRITICAL, 0, 50);
        verify(helper, never()).findByTenantIdAndSeverity(anyString(), any(AuditSeverity.class));
    }

    @Test
    @DisplayName("pagination arguments are validated before touching the datastore")
    void pagination_isValidated() {
        assertThatIllegalArgumentException().isThrownBy(() -> service.findByTenant("acme", -1, 10));
        assertThatIllegalArgumentException().isThrownBy(() -> service.findByTenant("acme", 0, 0));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> service.findByTenantAndAction("acme", AuditAction.LOGIN, -1, 10));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> service.findByTenantAndSeverity("acme", AuditSeverity.INFO, 0, -5));

        verifyNoInteractions(helper);
    }

    @Test
    @DisplayName("findLatest and the count methods delegate to the helper")
    void readMethods_delegate() {
        AuditEntry latest = AuditEntry.builder("acme", AuditAction.LOGIN).build();
        when(helper.findFirstByTenantIdOrderByCreatedAtDesc("acme")).thenReturn(Optional.of(latest));
        when(helper.countByTenantId("acme")).thenReturn(7L);
        when(helper.countByTenantIdAndSeverity("acme", AuditSeverity.CRITICAL)).thenReturn(2L);

        assertThat(service.findLatest("acme")).contains(latest);
        assertThat(service.count("acme")).isEqualTo(7L);
        assertThat(service.countBySeverity("acme", AuditSeverity.CRITICAL)).isEqualTo(2L);
    }

    // ── Erasure ───────────────────────────────────────────────────────────────

    @Test
    @DisplayName("deleteAll is a single bulk delete and does not count first")
    void deleteAll_usesBulkDeleteCount() {
        when(helper.deleteByTenantId("acme")).thenReturn(42L);

        service.deleteAll("acme");

        verify(helper).deleteByTenantId("acme");
        verify(helper, never()).countByTenantId(anyString());
        verify(helper, never()).save(any());
    }

    // ── Tenant identity ───────────────────────────────────────────────────────

    @Test
    @DisplayName("tenant-scoped methods reject a tenant id that does not match the bound tenant")
    void tenantScopedMethods_rejectMismatch() {
        TenantContext.set(TenantDetails.builder("acme")
                .plan(TenantPlan.FREE).status(TenantStatus.ACTIVE).build());

        assertThatThrownBy(() -> service.findByTenant("globex", 0, 10))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.findByTenantAndAction("globex", AuditAction.LOGIN, 0, 10))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.findByTenantAndSeverity("globex", AuditSeverity.INFO, 0, 10))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.findLatest("globex"))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.count("globex"))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.countBySeverity("globex", AuditSeverity.INFO))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.deleteAll("globex"))
                .isInstanceOf(TenantMismatchException.class);

        verifyNoInteractions(helper);
    }

    @Test
    @DisplayName("a matching tenant id is accepted")
    void tenantScopedMethods_acceptMatchingTenant() {
        TenantContext.set(TenantDetails.builder("acme")
                .plan(TenantPlan.FREE).status(TenantStatus.ACTIVE).build());
        when(helper.findByTenantIdOrderByCreatedAtDesc(eq("acme"), anyInt(), anyInt())).thenReturn(List.of());

        assertThat(service.findByTenant("acme", 0, 10)).isEmpty();
    }

    @Test
    @DisplayName("an already stored entry cannot be re-logged (no in-place mutation of audit rows)")
    void log_doesNotMutateAPersistedEntry() {
        AuditEntry stored = new AuditEntry();
        stored.setTenantId("acme");
        stored.setAction(AuditAction.UPDATE);
        stored.setActor("alice");
        stored.setSeverity(AuditSeverity.INFO);
        stored.setId(9L);
        stored.markImmutable(); // @PostLoad

        assertThatThrownBy(() -> service.log(stored))
                .isInstanceOf(UnsupportedOperationException.class);
        verify(helper, never()).save(any());
    }

    @Test
    @DisplayName("read methods keep the permission gate")
    void readMethods_requirePermission() throws Exception {
        for (String name : List.of("findByTenant", "findByTenantAndAction", "findByTenantAndSeverity",
                "findLatest", "count", "countBySeverity")) {
            boolean annotated = false;
            for (Method m : DatabaseTenantAuditService.class.getMethods()) {
                if (m.getName().equals(name)
                        && m.getAnnotation(com.holonplatform.multitenant.permissions.annotation.RequiresPermission.class) != null) {
                    annotated = true;
                }
            }
            assertThat(annotated).as("method %s must be permission-gated", name).isTrue();
        }
        Method deleteAll = DatabaseTenantAuditService.class.getMethod("deleteAll", String.class);
        assertThat(deleteAll.getAnnotation(
                com.holonplatform.multitenant.permissions.annotation.RequiresPermission.class)).isNotNull();
    }

    @Test
    @DisplayName("entries without a createdAt still get one, and it is always UTC-ish now")
    void log_setsCreatedAtOnFreshEntries() {
        AuditEntry entry = new AuditEntry();
        entry.setTenantId("acme");
        entry.setAction(AuditAction.CREATE);
        entry.setActor("alice");
        entry.setSeverity(AuditSeverity.INFO);
        Instant before = Instant.now();

        service.log(entry);

        assertThat(entry.getCreatedAt()).isAfterOrEqualTo(before);
    }
}

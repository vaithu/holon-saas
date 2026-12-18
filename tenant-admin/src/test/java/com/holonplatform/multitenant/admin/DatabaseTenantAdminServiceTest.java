package com.holonplatform.multitenant.admin;

import com.holonplatform.multitenant.CachingTenantDetailsLoader;
import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.admin.internal.DatabaseTenantAdminService;
import com.holonplatform.multitenant.admin.internal.TenantDetailsDatastoreHelper;
import com.holonplatform.multitenant.admin.service.TenantAdminAuthorizer;
import com.holonplatform.multitenant.admin.service.TenantDataPurger;
import com.holonplatform.multitenant.event.TenantStatusChangedEvent;
import com.holonplatform.multitenant.lifecycle.TenantSchemaCleanup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class DatabaseTenantAdminServiceTest {

    private TenantDetailsDatastoreHelper helper;
    private CachingTenantDetailsLoader cache;
    private List<Object> published;
    private List<String> purged;
    private AtomicBoolean authorized;
    private TenantAdminAuthorizer authorizer;
    private ApplicationEventPublisher publisher;
    private DatabaseTenantAdminService service;

    @BeforeEach
    void setUp() {
        helper = mock(TenantDetailsDatastoreHelper.class);
        cache = mock(CachingTenantDetailsLoader.class);
        published = new ArrayList<>();
        purged = new ArrayList<>();
        authorized = new AtomicBoolean(true);
        authorizer = operation -> {
            if (!authorized.get()) {
                throw new SecurityException("denied: " + operation);
            }
        };
        publisher = event -> published.add(event);
        TenantDataPurger purger = purged::add;
        service = new DatabaseTenantAdminService(helper, Optional.of(cache), authorizer, publisher, List.of(purger));
    }

    private DatabaseTenantAdminService serviceWith(List<TenantDataPurger> purgers,
            TenantSchemaCleanup schemaCleanup, boolean deleteRequiresErasureParticipant) {
        return new DatabaseTenantAdminService(helper, Optional.of(cache), authorizer, publisher, purgers,
                null, null, schemaCleanup, deleteRequiresErasureParticipant);
    }

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TenantContext.clear();
    }

    private static TenantDetails tenant(String id, TenantStatus status) {
        return TenantDetails.builder(id).name(id).plan(TenantPlan.FREE).status(status).build();
    }

    @Test
    @DisplayName("every public method is denied when the authorizer rejects")
    void authorizerAppliedToEveryMethod() {
        authorized.set(false);
        assertThatThrownBy(() -> service.findAll()).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.search("x")).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.findById("acme")).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.save(tenant("acme", TenantStatus.ACTIVE))).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.delete("acme")).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.suspend("acme")).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.activate("acme")).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.countAll()).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.countByStatus(TenantStatus.ACTIVE)).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.countByPlan(TenantPlan.FREE)).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.findSlice(0, 10, null)).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.count(null)).isInstanceOf(SecurityException.class);
        verifyNoInteractions(helper);
    }

    @Test
    @DisplayName("datastore access runs in platform scope")
    void wrapsDatastoreAccessInPlatformScope() {
        AtomicBoolean sawPlatformScope = new AtomicBoolean(false);
        when(helper.findAll()).thenAnswer(inv -> {
            sawPlatformScope.set(TenantContext.isPlatformScope());
            return List.of();
        });
        service.findAll();
        assertThat(sawPlatformScope).isTrue();
        assertThat(TenantContext.isPlatformScope()).isFalse();
    }

    @Test
    @DisplayName("suspend publishes event and evicts cache only after commit")
    void suspendAfterCommit() {
        TransactionSynchronizationManager.initSynchronization();
        when(helper.findById("acme")).thenReturn(Optional.of(tenant("acme", TenantStatus.ACTIVE)));
        when(helper.save(any())).thenAnswer(inv -> inv.getArgument(0));

        TenantDetails suspended = service.suspend("acme");
        assertThat(suspended.status()).isEqualTo(TenantStatus.SUSPENDED);

        assertThat(published).isEmpty();
        verify(cache, never()).invalidate(anyString());

        List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
        syncs.forEach(TransactionSynchronization::afterCommit);

        assertThat(published).hasSize(1);
        TenantStatusChangedEvent event = (TenantStatusChangedEvent) published.get(0);
        assertThat(event.getTenantId()).isEqualTo("acme");
        assertThat(event.getPreviousStatus()).isEqualTo(TenantStatus.ACTIVE);
        assertThat(event.getNewStatus()).isEqualTo(TenantStatus.SUSPENDED);
        verify(cache).invalidate("acme");
    }

    @Test
    @DisplayName("activate publishes ACTIVE event after commit")
    void activateAfterCommit() {
        TransactionSynchronizationManager.initSynchronization();
        when(helper.findById("acme")).thenReturn(Optional.of(tenant("acme", TenantStatus.SUSPENDED)));
        when(helper.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.activate("acme");
        assertThat(published).isEmpty();
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        TenantStatusChangedEvent event = (TenantStatusChangedEvent) published.get(0);
        assertThat(event.getPreviousStatus()).isEqualTo(TenantStatus.SUSPENDED);
        assertThat(event.getNewStatus()).isEqualTo(TenantStatus.ACTIVE);
        verify(cache).invalidate("acme");
    }

    @Test
    @DisplayName("delete refuses a tenant that is not already DELETED")
    void deleteRefusesNonDeletedTenant() {
        when(helper.findById("acme")).thenReturn(Optional.of(tenant("acme", TenantStatus.ACTIVE)));
        assertThatThrownBy(() -> service.delete("acme"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DELETED");
        verify(helper, never()).delete("acme");
    }

    @Test
    @DisplayName("delete purges before removing the DELETED tenant row and publishes after commit")
    void deleteDeletedTenant() {
        TransactionSynchronizationManager.initSynchronization();
        when(helper.findById("acme")).thenReturn(Optional.of(tenant("acme", TenantStatus.DELETED)));
        List<String> calls = new ArrayList<>();
        doAnswer(inv -> {
            calls.add("deleteRow");
            return null;
        }).when(helper).delete("acme");
        DatabaseTenantAdminService ordered = serviceWith(List.of(id -> calls.add("purge")), null, true);

        ordered.delete("acme");
        // Purge participants run inside the transaction, before the registry row is deleted.
        assertThat(calls).containsExactly("purge", "deleteRow");
        assertThat(published).isEmpty();
        verify(cache, never()).invalidate(anyString());

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertThat(published).hasSize(1);
        verify(cache).invalidate("acme");
    }

    @Test
    @DisplayName("delete aborts and keeps the row when a purger throws")
    void deleteAbortsWhenPurgerFails() {
        when(helper.findById("acme")).thenReturn(Optional.of(tenant("acme", TenantStatus.DELETED)));
        DatabaseTenantAdminService failing = serviceWith(
                List.of(tenantId -> {
                    throw new IllegalStateException("purge database unreachable");
                }), null, true);

        assertThatThrownBy(() -> failing.delete("acme"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("purge database unreachable");
        verify(helper, never()).delete("acme");
        assertThat(published).isEmpty();
        verify(cache, never()).invalidate(anyString());
    }

    @Test
    @DisplayName("delete fails closed when no purge participant exists and the opt-out is not set")
    void deleteFailsClosedWithoutParticipant() {
        when(helper.findById("acme")).thenReturn(Optional.of(tenant("acme", TenantStatus.DELETED)));
        DatabaseTenantAdminService noParticipant = serviceWith(List.of(), null, true);

        assertThatThrownBy(() -> noParticipant.delete("acme"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TenantOffboardingService.terminate")
                .hasMessageContaining("holon.tenant.admin.delete-requires-erasure-participant");
        verify(helper, never()).delete("acme");
    }

    @Test
    @DisplayName("delete proceeds without participants when the fail-closed property is disabled")
    void deleteProceedsWhenFailClosedDisabled() {
        TransactionSynchronizationManager.initSynchronization();
        when(helper.findById("acme")).thenReturn(Optional.of(tenant("acme", TenantStatus.DELETED)));
        DatabaseTenantAdminService noParticipant = serviceWith(List.of(), null, false);

        noParticipant.delete("acme");

        verify(helper).delete("acme");
        assertThat(published).isEmpty();
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertThat(published).hasSize(1);
        verify(cache).invalidate("acme");
    }

    @Test
    @DisplayName("delete drops the tenant schema and evicts its pool in platform scope before removing the row")
    void deleteDropsSchemaThroughTenantSchemaCleanup() {
        when(helper.findById("acme")).thenReturn(Optional.of(tenant("acme", TenantStatus.DELETED)));
        TenantSchemaCleanup cleanup = mock(TenantSchemaCleanup.class);
        when(cleanup.canDropSchema()).thenReturn(true);
        AtomicBoolean dropSawPlatformScope = new AtomicBoolean(false);
        AtomicBoolean evictSawPlatformScope = new AtomicBoolean(false);
        List<String> calls = new ArrayList<>();
        doAnswer(inv -> {
            dropSawPlatformScope.set(TenantContext.isPlatformScope());
            calls.add("dropSchema");
            return null;
        }).when(cleanup).dropSchema("acme");
        doAnswer(inv -> {
            evictSawPlatformScope.set(TenantContext.isPlatformScope());
            calls.add("evictTenantPool");
            return null;
        }).when(cleanup).evictTenantPool("acme");
        doAnswer(inv -> {
            calls.add("deleteRow");
            return null;
        }).when(helper).delete("acme");
        DatabaseTenantAdminService schemaOnly = serviceWith(List.of(), cleanup, true);

        schemaOnly.delete("acme");

        assertThat(dropSawPlatformScope).isTrue();
        assertThat(evictSawPlatformScope).isTrue();
        assertThat(calls).containsExactly("dropSchema", "evictTenantPool", "deleteRow");
        verify(cleanup).dropSchema("acme");
        verify(cleanup).evictTenantPool("acme");
    }

    @Test
    @DisplayName("a schema cleanup that cannot drop a schema does not satisfy the fail-closed delete check")
    void deleteFailsClosedWhenSchemaCleanupCannotDrop() {
        when(helper.findById("acme")).thenReturn(Optional.of(tenant("acme", TenantStatus.DELETED)));
        TenantSchemaCleanup incapable = mock(TenantSchemaCleanup.class);
        when(incapable.canDropSchema()).thenReturn(false);
        DatabaseTenantAdminService svc = serviceWith(List.of(), incapable, true);

        assertThatThrownBy(() -> svc.delete("acme"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("holon.tenant.admin.delete-requires-erasure-participant");
        verify(helper, never()).delete("acme");
        verify(incapable, never()).dropSchema(anyString());
    }

    @Test
    @DisplayName("a purger erases the tenant even when the schema cleanup cannot drop a schema")
    void deleteWithPurgerSkipsSchemaDropWhenCleanupCannotDrop() {
        when(helper.findById("acme")).thenReturn(Optional.of(tenant("acme", TenantStatus.DELETED)));
        TenantSchemaCleanup incapable = mock(TenantSchemaCleanup.class);
        when(incapable.canDropSchema()).thenReturn(false);
        List<String> purged = new ArrayList<>();
        DatabaseTenantAdminService svc = serviceWith(List.of(purged::add), incapable, true);

        svc.delete("acme");

        assertThat(purged).containsExactly("acme");
        verify(incapable, never()).dropSchema(anyString());
        verify(incapable).evictTenantPool("acme");
        verify(helper).delete("acme");
    }

    @Test
    @DisplayName("a purger that reports canPurge == false does not satisfy the fail-closed delete check")
    void deleteFailsClosedWhenOnlyPurgerIsIncapable() {
        when(helper.findById("acme")).thenReturn(Optional.of(tenant("acme", TenantStatus.DELETED)));
        IncapablePurger incapable = new IncapablePurger();
        DatabaseTenantAdminService svc = serviceWith(List.of(incapable), null, true);

        assertThatThrownBy(() -> svc.delete("acme"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no TenantDataPurger bean is registered")
                .hasMessageContaining("holon.tenant.admin.delete-requires-erasure-participant")
                .hasMessageContaining(IncapablePurger.class.getName());
        assertThat(incapable.purged).isEmpty();
        verify(helper, never()).delete("acme");
    }

    @Test
    @DisplayName("an incapable purger is skipped while a capable participant still erases and deletes")
    void deleteSkipsIncapablePurgerAndRunsCapableOne() {
        when(helper.findById("acme")).thenReturn(Optional.of(tenant("acme", TenantStatus.DELETED)));
        IncapablePurger incapable = new IncapablePurger();
        TenantDataPurger capable = mock(TenantDataPurger.class);
        when(capable.canPurge("acme")).thenReturn(true);
        DatabaseTenantAdminService svc = serviceWith(List.of(incapable, capable), null, true);

        svc.delete("acme");

        assertThat(incapable.purged).isEmpty();
        verify(capable).purge("acme");
        verify(helper).delete("acme");
    }

    @Test
    @DisplayName("delete of a missing tenant is a no-op")
    void deleteMissingTenantIsNoOp() {
        when(helper.findById("ghost")).thenReturn(Optional.empty());
        assertThatCode(() -> service.delete("ghost")).doesNotThrowAnyException();
        verify(helper, never()).delete(anyString());
    }

    @Test
    @DisplayName("findSlice validates offset and limit")
    void findSliceValidatesPagination() {
        assertThatIllegalArgumentException().isThrownBy(() -> service.findSlice(-1, 10, null));
        assertThatIllegalArgumentException().isThrownBy(() -> service.findSlice(0, 0, null));
        verifyNoInteractions(helper);
    }

    @Test
    @DisplayName("search delegates filtering and sorting to the query helper")
    void searchDelegatesToQueryHelper() {
        // The service passes a non-blank term straight through; trimming is the query helper's job.
        when(helper.search("  acme ")).thenReturn(List.of(tenant("acme", TenantStatus.ACTIVE)));
        List<TenantDetails> result = service.search("  acme ");
        assertThat(result).hasSize(1);
        verify(helper).search("  acme ");
        verify(helper, never()).findAll();
    }

    @Test
    @DisplayName("a blank search term falls back to findAll")
    void searchBlankTermUsesFindAll() {
        when(helper.findAll()).thenReturn(List.of(tenant("acme", TenantStatus.ACTIVE)));
        assertThat(service.search("   ")).hasSize(1);
        verify(helper).findAll();
        verify(helper, never()).search(anyString());
    }

    /** Purger that explicitly reports it cannot erase this tenant's data. */
    private static final class IncapablePurger implements TenantDataPurger {

        private final List<String> purged = new ArrayList<>();

        @Override
        public boolean canPurge(String tenantId) {
            return false;
        }

        @Override
        public void purge(String tenantId) {
            purged.add(tenantId);
        }
    }

    @Test
    @DisplayName("save evicts cache after commit")
    void saveEvictsAfterCommit() {
        TransactionSynchronizationManager.initSynchronization();
        when(helper.save(any())).thenAnswer(inv -> inv.getArgument(0));
        service.save(tenant("acme", TenantStatus.ACTIVE));
        verify(cache, never()).invalidate(anyString());
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verify(cache).invalidate("acme");
    }
}

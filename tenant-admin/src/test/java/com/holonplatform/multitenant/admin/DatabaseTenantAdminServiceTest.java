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
    private DatabaseTenantAdminService service;

    @BeforeEach
    void setUp() {
        helper = mock(TenantDetailsDatastoreHelper.class);
        cache = mock(CachingTenantDetailsLoader.class);
        published = new ArrayList<>();
        purged = new ArrayList<>();
        authorized = new AtomicBoolean(true);
        TenantAdminAuthorizer authorizer = operation -> {
            if (!authorized.get()) {
                throw new SecurityException("denied: " + operation);
            }
        };
        ApplicationEventPublisher publisher = event -> published.add(event);
        TenantDataPurger purger = purged::add;
        service = new DatabaseTenantAdminService(helper, Optional.of(cache), authorizer, publisher, List.of(purger));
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
    @DisplayName("delete removes a DELETED tenant, runs purgers and publishes after commit")
    void deleteDeletedTenant() {
        TransactionSynchronizationManager.initSynchronization();
        when(helper.findById("acme")).thenReturn(Optional.of(tenant("acme", TenantStatus.DELETED)));

        service.delete("acme");
        verify(helper).delete("acme");
        assertThat(purged).isEmpty();
        assertThat(published).isEmpty();

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertThat(purged).containsExactly("acme");
        assertThat(published).hasSize(1);
        verify(cache).invalidate("acme");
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

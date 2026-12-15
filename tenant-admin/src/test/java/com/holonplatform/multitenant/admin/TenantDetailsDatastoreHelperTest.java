package com.holonplatform.multitenant.admin;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantDetailsRepository;
import com.holonplatform.multitenant.admin.internal.TenantDetailsDatastoreHelper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class TenantDetailsDatastoreHelperTest {

    @Test
    @DisplayName("delete is a no-op when the tenant id is missing")
    void deleteMissingIdIsNoOp() {
        TenantDetailsRepository repo = mock(TenantDetailsRepository.class);
        EntityManager em = mock(EntityManager.class);
        when(repo.findById("ghost")).thenReturn(Optional.empty());
        TenantDetailsDatastoreHelper helper = new TenantDetailsDatastoreHelper(repo, em);
        assertThatCode(() -> helper.delete("ghost")).doesNotThrowAnyException();
        verify(repo, never()).deleteById(anyString());
        verify(repo, never()).delete(any(TenantDetails.class));
    }

    @Test
    @DisplayName("delete removes an existing tenant")
    void deleteExistingTenant() {
        TenantDetailsRepository repo = mock(TenantDetailsRepository.class);
        EntityManager em = mock(EntityManager.class);
        TenantDetails t = TenantDetails.builder("acme").build();
        when(repo.findById("acme")).thenReturn(Optional.of(t));
        TenantDetailsDatastoreHelper helper = new TenantDetailsDatastoreHelper(repo, em);
        helper.delete("acme");
        verify(repo).delete(t);
    }

    @Test
    @DisplayName("findSlice validates pagination")
    void findSliceValidatesPagination() {
        TenantDetailsDatastoreHelper helper = new TenantDetailsDatastoreHelper(
                mock(TenantDetailsRepository.class), mock(EntityManager.class));
        assertThatIllegalArgumentException().isThrownBy(() -> helper.findSlice(-1, 5, null));
        assertThatIllegalArgumentException().isThrownBy(() -> helper.findSlice(0, 0, null));
        assertThatIllegalArgumentException().isThrownBy(() -> helper.findSlice(0, -2, null));
    }

    @Test
    @DisplayName("findSlice applies offset/limit in the query")
    @SuppressWarnings("unchecked")
    void findSliceAppliesPaginationInQuery() {
        TenantDetailsRepository repo = mock(TenantDetailsRepository.class);
        EntityManager em = mock(EntityManager.class);
        TypedQuery<TenantDetails> query = mock(TypedQuery.class);
        when(em.createQuery(anyString(), eq(TenantDetails.class))).thenReturn(query);
        when(query.setFirstResult(anyInt())).thenReturn(query);
        when(query.setMaxResults(anyInt())).thenReturn(query);
        when(query.getResultList()).thenReturn(List.of());
        TenantDetailsDatastoreHelper helper = new TenantDetailsDatastoreHelper(repo, em);

        helper.findSlice(10, 5, "acme");

        verify(query).setFirstResult(10);
        verify(query).setMaxResults(5);
        verify(query).setParameter(eq("term"), eq("%acme%"));
    }
}

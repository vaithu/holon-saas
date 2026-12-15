package com.holonplatform.multitenant.audit;

import com.holonplatform.core.datastore.DataTarget;
import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.core.datastore.Datastore.OperationResult;
import com.holonplatform.core.datastore.Datastore.OperationType;
import com.holonplatform.core.datastore.DatastoreOperations.WriteOption;
import com.holonplatform.core.datastore.bulk.BulkDelete;
import com.holonplatform.core.property.PropertyBox;
import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.multitenant.audit.internal.AuditEntryDatastoreHelper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link AuditEntryDatastoreHelper} — the erase path in particular.
 *
 * <p>A mocked Holon {@link Datastore} stands in for the JPA datastore so the generated operation
 * can be asserted without a database. Pagination is delegated to Holon's own
 * {@code findSlice(limit, offset, ...)}, which is what issues {@code LIMIT}/{@code OFFSET};
 * {@link DatabaseTenantAuditServiceTest} asserts that the service calls those paginated
 * overloads instead of the full-scan ones.
 */
class AuditEntryDatastoreHelperTest {

    private static Datastore bulkDeletingDatastore(long affectedRows, BulkDelete bulkDelete) {
        Datastore datastore = mock(Datastore.class);
        when(datastore.bulkDelete(any(DataTarget.class), any(WriteOption[].class))).thenReturn(bulkDelete);
        when(bulkDelete.filter(any(QueryFilter.class))).thenReturn(bulkDelete);
        when(bulkDelete.execute()).thenReturn(OperationResult.builder()
                .type(OperationType.DELETE)
                .affectedCount(affectedRows)
                .build());
        return datastore;
    }

    @Test
    @DisplayName("deleteByTenantId issues a single bulk DELETE and returns its affected-row count")
    void deleteByTenantId_isBulkDelete() {
        BulkDelete bulkDelete = mock(BulkDelete.class);
        Datastore datastore = bulkDeletingDatastore(17L, bulkDelete);
        AuditEntryDatastoreHelper helper = new AuditEntryDatastoreHelper(datastore);

        long deleted = helper.deleteByTenantId("acme");

        assertThat(deleted).isEqualTo(17L);
        verify(datastore).bulkDelete(any(DataTarget.class), any(WriteOption[].class));
        verify(bulkDelete).filter(any(QueryFilter.class));
        verify(bulkDelete).execute();
        // The previous implementation loaded one row and deleted that single row.
        verify(datastore, never()).delete(any(DataTarget.class), any(PropertyBox.class),
                any(WriteOption[].class));
    }

    @Test
    @DisplayName("deleteByTenantId reports zero when the tenant has no entries")
    void deleteByTenantId_reportsZero() {
        BulkDelete bulkDelete = mock(BulkDelete.class);
        Datastore datastore = bulkDeletingDatastore(0L, bulkDelete);
        AuditEntryDatastoreHelper helper = new AuditEntryDatastoreHelper(datastore);

        assertThat(helper.deleteByTenantId("ghost")).isZero();
    }

    @Test
    @DisplayName("deleteByTenantId rejects a null tenant id")
    void deleteByTenantId_rejectsNull() {
        AuditEntryDatastoreHelper helper = new AuditEntryDatastoreHelper(mock(Datastore.class));

        assertThatNullPointerException().isThrownBy(() -> helper.deleteByTenantId(null));
    }

    @Test
    @DisplayName("the helper rejects a null datastore")
    void constructor_rejectsNullDatastore() {
        assertThatNullPointerException().isThrownBy(() -> new AuditEntryDatastoreHelper(null));
    }
}

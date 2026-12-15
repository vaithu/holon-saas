package com.holonplatform.multitenant.quotas;

import com.holonplatform.multitenant.quotas.exception.QuotaStoreException;
import com.holonplatform.multitenant.quotas.internal.DataSourceQuotaUsageCounterStore;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.Statement;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests for {@link DataSourceQuotaUsageCounterStore} against an in-memory H2 database — the real
 * SQL, including the conditional UPDATE that is the cross-instance admission arbiter.
 */
class DataSourceQuotaUsageCounterStoreTest {

    private static final String TENANT = "acme";
    private static final String KEY = "max.users";

    private DataSourceQuotaUsageCounterStore store;

    @BeforeEach
    void createSchema() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        dataSource.setPassword("");
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE tenant_quota_usage ("
                    + "tenant_id VARCHAR(100) NOT NULL,"
                    + "quota_key VARCHAR(100) NOT NULL,"
                    + "used_units BIGINT NOT NULL DEFAULT 0,"
                    + "updated_at TIMESTAMP,"
                    + "CONSTRAINT pk_tenant_quota_usage PRIMARY KEY (tenant_id, quota_key),"
                    + "CONSTRAINT ck_tenant_quota_usage_non_negative CHECK (used_units >= 0))");
        }
        store = new DataSourceQuotaUsageCounterStore(dataSource);
    }

    @Test
    @DisplayName("an absent counter reads as zero")
    void absentCounter_isZero() {
        assertThat(store.currentUsage(TENANT, KEY)).isZero();
    }

    @Test
    @DisplayName("the first reservation seeds the counter from the providers and admits inside the limit")
    void tryReserve_seedsAndAdmits() {
        assertThat(store.tryReserve(TENANT, KEY, 2L, 5L, 1L)).isTrue();
        // seeded at 1, plus the 2 reserved = 3
        assertThat(store.currentUsage(TENANT, KEY)).isEqualTo(3L);
    }

    @Test
    @DisplayName("a reservation that would exceed the limit is refused and leaves the counter alone")
    void tryReserve_refusesAtLimit() {
        store.tryReserve(TENANT, KEY, 4L, 5L, 1L); // 1 + 4 = 5, at the limit

        assertThat(store.tryReserve(TENANT, KEY, 1L, 5L, 1L)).isFalse();
        assertThat(store.currentUsage(TENANT, KEY)).isEqualTo(5L);
    }

    @Test
    @DisplayName("a negative limit means unlimited but the usage is still counted")
    void tryReserve_unlimitedStillCounts() {
        assertThat(store.tryReserve(TENANT, KEY, 1_000L, -1L, 0L)).isTrue();
        assertThat(store.tryReserve(TENANT, KEY, 1_000L, -1L, 0L)).isTrue();
        assertThat(store.currentUsage(TENANT, KEY)).isEqualTo(2_000L);
    }

    @Test
    @DisplayName("release gives units back and never drives the counter below zero")
    void release_decrementsAndFloorsAtZero() {
        store.tryReserve(TENANT, KEY, 3L, 10L, 0L);

        store.release(TENANT, KEY, 2L);
        assertThat(store.currentUsage(TENANT, KEY)).isEqualTo(1L);

        store.release(TENANT, KEY, 50L);
        assertThat(store.currentUsage(TENANT, KEY)).isZero();
    }

    @Test
    @DisplayName("resetUsage overwrites the counter, creating the row when it does not exist yet")
    void resetUsage_createsOrUpdates() {
        store.resetUsage(TENANT, KEY, 7L);
        assertThat(store.currentUsage(TENANT, KEY)).isEqualTo(7L);

        store.resetUsage(TENANT, KEY, 2L);
        assertThat(store.currentUsage(TENANT, KEY)).isEqualTo(2L);
    }

    @Test
    @DisplayName("counters are per tenant and per quota key")
    void counters_areIsolatedPerTenantAndKey() {
        store.tryReserve("acme", KEY, 1L, 10L, 0L);
        store.tryReserve("globex", KEY, 1L, 10L, 0L);
        store.tryReserve("acme", "max.contacts", 1L, 10L, 0L);

        assertThat(store.currentUsage("acme", KEY)).isEqualTo(1L);
        assertThat(store.currentUsage("globex", KEY)).isEqualTo(1L);
        assertThat(store.currentUsage("acme", "max.contacts")).isEqualTo(1L);
    }

    @Test
    @DisplayName("the store reports itself reachable while the database answers")
    void isReachable_true() {
        assertThat(store.isReachable()).isTrue();
    }

    @Test
    @DisplayName("a broken store fails closed by throwing rather than reporting zero usage")
    void brokenStore_throwsQuotaStoreException() {
        JdbcDataSource broken = new JdbcDataSource();
        // No such database / closed in-memory database: connecting is not possible.
        broken.setURL("jdbc:h2:mem:does-not-exist-" + UUID.randomUUID() + ";IFEXISTS=TRUE");
        DataSourceQuotaUsageCounterStore brokenStore = new DataSourceQuotaUsageCounterStore(broken);

        assertThatThrownBy(() -> brokenStore.tryReserve(TENANT, KEY, 1L, 5L, 0L))
                .isInstanceOf(QuotaStoreException.class);
        assertThat(brokenStore.isReachable()).isFalse();
    }
}

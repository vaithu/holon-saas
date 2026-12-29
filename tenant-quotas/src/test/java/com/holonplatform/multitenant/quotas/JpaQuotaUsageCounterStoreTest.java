package com.holonplatform.multitenant.quotas;

import com.holonplatform.multitenant.HolonSaasRepositoryFactory;
import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.quotas.exception.QuotaStoreException;
import com.holonplatform.multitenant.quotas.internal.JpaQuotaUsageCounterStore;
import com.holonplatform.multitenant.quotas.internal.TenantQuotaUsageRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

/**
 * Tests for {@link JpaQuotaUsageCounterStore} against a real Hibernate persistence unit on
 * in-memory H2 (no Docker) — the real @Modifying statements, including the conditional UPDATE
 * that is the cross-instance admission arbiter.
 */
class JpaQuotaUsageCounterStoreTest {

    private static final String TENANT = "acme";
    private static final String KEY = "max.users";

    @AfterEach
    void clearTenantContext() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("an absent counter reads as zero")
    void absentCounter_isZero() {
        runWithJpa(ctx -> assertThat(store(ctx).currentUsage(TENANT, KEY)).isZero());
    }

    @Test
    @DisplayName("the first reservation seeds the counter from the providers and admits inside the limit")
    void tryReserve_seedsAndAdmits() {
        runWithJpa(ctx -> {
            JpaQuotaUsageCounterStore store = store(ctx);

            assertThat(store.tryReserve(TENANT, KEY, 2L, 5L, 1L)).isTrue();
            // seeded at 1, plus the 2 reserved = 3
            assertThat(store.currentUsage(TENANT, KEY)).isEqualTo(3L);
        });
    }

    @Test
    @DisplayName("a reservation that would exceed the limit is refused and leaves the counter alone")
    void tryReserve_refusesAtLimit() {
        runWithJpa(ctx -> {
            JpaQuotaUsageCounterStore store = store(ctx);

            store.tryReserve(TENANT, KEY, 4L, 5L, 1L); // 1 + 4 = 5, at the limit

            assertThat(store.tryReserve(TENANT, KEY, 1L, 5L, 1L)).isFalse();
            assertThat(store.currentUsage(TENANT, KEY)).isEqualTo(5L);
        });
    }

    @Test
    @DisplayName("a negative limit means unlimited but the usage is still counted")
    void tryReserve_unlimitedStillCounts() {
        runWithJpa(ctx -> {
            JpaQuotaUsageCounterStore store = store(ctx);

            assertThat(store.tryReserve(TENANT, KEY, 1_000L, -1L, 0L)).isTrue();
            assertThat(store.tryReserve(TENANT, KEY, 1_000L, -1L, 0L)).isTrue();
            assertThat(store.currentUsage(TENANT, KEY)).isEqualTo(2_000L);
        });
    }

    @Test
    @DisplayName("release gives units back and never drives the counter below zero")
    void release_decrementsAndFloorsAtZero() {
        runWithJpa(ctx -> {
            JpaQuotaUsageCounterStore store = store(ctx);
            store.tryReserve(TENANT, KEY, 3L, 10L, 0L);

            store.release(TENANT, KEY, 2L);
            assertThat(store.currentUsage(TENANT, KEY)).isEqualTo(1L);

            store.release(TENANT, KEY, 50L);
            assertThat(store.currentUsage(TENANT, KEY)).isZero();
        });
    }

    @Test
    @DisplayName("resetUsage overwrites the counter, creating the row when it does not exist yet")
    void resetUsage_createsOrUpdates() {
        runWithJpa(ctx -> {
            JpaQuotaUsageCounterStore store = store(ctx);

            store.resetUsage(TENANT, KEY, 7L);
            assertThat(store.currentUsage(TENANT, KEY)).isEqualTo(7L);

            store.resetUsage(TENANT, KEY, 2L);
            assertThat(store.currentUsage(TENANT, KEY)).isEqualTo(2L);
        });
    }

    @Test
    @DisplayName("counters are per tenant and per quota key")
    void counters_areIsolatedPerTenantAndKey() {
        runWithJpa(ctx -> {
            JpaQuotaUsageCounterStore store = store(ctx);
            store.tryReserve("acme", KEY, 1L, 10L, 0L);
            store.tryReserve("globex", KEY, 1L, 10L, 0L);
            store.tryReserve("acme", "max.contacts", 1L, 10L, 0L);

            assertThat(store.currentUsage("acme", KEY)).isEqualTo(1L);
            assertThat(store.currentUsage("globex", KEY)).isEqualTo(1L);
            assertThat(store.currentUsage("acme", "max.contacts")).isEqualTo(1L);
        });
    }

    @Test
    @DisplayName("the store reports itself reachable while the database answers")
    void isReachable_true() {
        runWithJpa(ctx -> assertThat(store(ctx).isReachable()).isTrue());
    }

    @Test
    @DisplayName("two instances racing for the last unit produce exactly one admission")
    void concurrentReservations_admitExactlyOnce() throws Exception {
        runWithJpa(ctx -> {
            try {
                JpaQuotaUsageCounterStore store = store(ctx);
                int threads = 2;
                CyclicBarrier start = new CyclicBarrier(threads);
                ExecutorService pool = Executors.newFixedThreadPool(threads);
                try {
                    List<Future<Boolean>> results = new ArrayList<>();
                    for (int i = 0; i < threads; i++) {
                        results.add(pool.submit(() -> {
                            start.await(5, TimeUnit.SECONDS);
                            return store.tryReserve(TENANT, KEY, 1L, 1L, 0L);
                        }));
                    }
                    int admitted = 0;
                    for (Future<Boolean> result : results) {
                        if (result.get(15, TimeUnit.SECONDS)) {
                            admitted++;
                        }
                    }
                    assertThat(admitted).as("exactly one contender may take the last unit").isEqualTo(1);
                    assertThat(store.currentUsage(TENANT, KEY)).isEqualTo(1L);
                } finally {
                    pool.shutdownNow();
                }
            } catch (Exception e) {
                throw new IllegalStateException("Concurrent reservation test failed", e);
            }
        });
    }

    @Test
    @DisplayName("a broken store fails closed by throwing rather than reporting zero usage")
    void brokenStore_throwsQuotaStoreException() {
        TenantQuotaUsageRepository repository = Mockito.mock(TenantQuotaUsageRepository.class);
        when(repository.findUsedUnits(ArgumentMatchers.anyString(), ArgumentMatchers.anyString()))
                .thenThrow(new IllegalStateException("database down"));
        when(repository.probe()).thenThrow(new IllegalStateException("database down"));

        EntityManager entityManager = Mockito.mock(EntityManager.class);
        Mockito.doThrow(new IllegalStateException("database down")).when(entityManager).persist(Mockito.any());

        JpaQuotaUsageCounterStore brokenStore = new JpaQuotaUsageCounterStore(repository, entityManager,
                noTransaction());

        assertThatThrownBy(() -> brokenStore.tryReserve(TENANT, KEY, 1L, 5L, 0L))
                .isInstanceOf(QuotaStoreException.class);
        assertThatThrownBy(() -> brokenStore.currentUsage(TENANT, KEY))
                .isInstanceOf(QuotaStoreException.class);
        assertThatThrownBy(() -> brokenStore.resetUsage(TENANT, KEY, 1L))
                .isInstanceOf(QuotaStoreException.class);
        assertThat(brokenStore.isReachable()).isFalse();
    }

    @Test
    @DisplayName("counter operations stay in the caller's tenant schema; only the health probe uses platform scope")
    void onlyHealthProbeRunsInPlatformScope() {
        TenantQuotaUsageRepository repository = Mockito.mock(TenantQuotaUsageRepository.class);
        AtomicBoolean incrementSawPlatformScope = new AtomicBoolean(true);
        AtomicBoolean probeSawPlatformScope = new AtomicBoolean(false);

        when(repository.incrementGuarded(ArgumentMatchers.anyString(), ArgumentMatchers.anyString(),
                ArgumentMatchers.anyLong(), ArgumentMatchers.anyLong(), ArgumentMatchers.any(Instant.class)))
                .thenAnswer(invocation -> {
                    incrementSawPlatformScope.set(TenantContext.isPlatformScope());
                    return 1;
                });
        when(repository.probe()).thenAnswer(invocation -> {
            probeSawPlatformScope.set(TenantContext.isPlatformScope());
            return Integer.valueOf(1);
        });
        when(repository.findUsedUnits(ArgumentMatchers.anyString(), ArgumentMatchers.anyString()))
                .thenReturn(Optional.of(0L));

        JpaQuotaUsageCounterStore store = new JpaQuotaUsageCounterStore(repository,
                Mockito.mock(EntityManager.class), noTransaction());

        assertThat(store.tryReserve(TENANT, KEY, 1L, 5L, 0L)).isTrue();
        assertThat(incrementSawPlatformScope.get())
                .as("reservations must route through the caller's tenant schema, not the platform one")
                .isFalse();
        assertThat(store.currentUsage(TENANT, KEY)).isZero();

        assertThat(store.isReachable()).isTrue();
        assertThat(probeSawPlatformScope).as("the health probe runs in platform scope").isTrue();
        assertThat(TenantContext.isPlatformScope()).isFalse();
    }

    // -------------------------------------------------------------------------
    // Support
    // -------------------------------------------------------------------------

    private static JpaQuotaUsageCounterStore store(ApplicationContext ctx) {
        TenantQuotaUsageRepository repository = HolonSaasRepositoryFactory.create(
                TenantQuotaUsageRepository.class, ctx.getBean(EntityManagerFactory.class), ctx);
        return new JpaQuotaUsageCounterStore(repository,
                SharedEntityManagerCreator.createSharedEntityManager(ctx.getBean(EntityManagerFactory.class)),
                ctx.getBean(PlatformTransactionManager.class));
    }

    private static void runWithJpa(Consumer<ApplicationContext> assertions) {
        String jdbcUrl = "jdbc:h2:mem:quotas-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000";
        SimpleDriverDataSource dataSource = new SimpleDriverDataSource();
        dataSource.setDriverClass(org.h2.Driver.class);
        dataSource.setUrl(jdbcUrl);
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        DataSource typedDataSource = dataSource;

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        HibernateJpaAutoConfiguration.class,
                        TransactionAutoConfiguration.class,
                        AopAutoConfiguration.class))
                .withUserConfiguration(EntityScanConfig.class)
                .withBean(DataSource.class, () -> typedDataSource)
                .withPropertyValues(
                        "spring.jpa.hibernate.ddl-auto=create-drop",
                        // The counters are operator data: the entity maps them into the platform schema,
                        // so Hibernate has to create that schema along with the table.
                        "spring.jpa.properties.hibernate.hbm2ddl.create_namespaces=true",
                        "spring.jpa.open-in-view=false",
                        "spring.jpa.properties.jakarta.persistence.validation.mode=none",
                        "spring.jpa.properties.hibernate.integration.beanvalidation=false")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertions.accept(ctx);
                });
    }

    @EntityScan("com.holonplatform.multitenant.quotas.internal")
    static class EntityScanConfig {
    }

    /**
     * Runs the seed insert's callback without a transaction: these tests assert on the store's
     * routing and failure handling, not on transaction management.
     */
    private static TransactionOperations noTransaction() {
        return new TransactionOperations() {
            @Override
            public <T> T execute(TransactionCallback<T> action) {
                return action.doInTransaction(null);
            }
        };
    }
}

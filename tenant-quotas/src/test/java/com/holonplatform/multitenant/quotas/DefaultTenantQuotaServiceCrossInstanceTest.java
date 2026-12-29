package com.holonplatform.multitenant.quotas;

import com.holonplatform.multitenant.HolonSaasRepositoryFactory;
import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.quotas.exception.QuotaExceededException;
import com.holonplatform.multitenant.quotas.internal.DefaultTenantQuotaService;
import com.holonplatform.multitenant.quotas.internal.JpaQuotaUsageCounterStore;
import com.holonplatform.multitenant.quotas.internal.TenantQuotaUsageRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.transaction.PlatformTransactionManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;

import javax.sql.DataSource;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Cross-instance admission regression tests: two {@link DefaultTenantQuotaService} instances
 * share one H2 database through {@link JpaQuotaUsageCounterStore}, and each has a warm but stale
 * per-JVM usage cache. The database counter — not either cache — must decide the last unit.
 */
class DefaultTenantQuotaServiceCrossInstanceTest {

    private static final String TENANT = "acme";
    private static final QuotaKey KEY = QuotaKeys.MAX_CONTACTS;

    @AfterEach
    void clearTenantContext() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("two instances with warm stale caches cannot both take the last remaining unit")
    void twoInstancesWithStaleCaches_admitOnlyTheLastUnitOnce() {
        runWithJpa(ctx -> {
            bindTenant();
            AtomicLong liveUsage = new AtomicLong(0L);
            DefaultTenantQuotaService instanceA = service(ctx, liveUsage, 2L);
            DefaultTenantQuotaService instanceB = service(ctx, liveUsage, 2L);

            // Warm both per-JVM caches with usage=0 — then the real count moves to 1 (limit 2,
            // exactly one unit left) without either cache being invalidated.
            assertThat(instanceA.checkQuota(TENANT, KEY).currentUsage()).isZero();
            assertThat(instanceB.checkQuota(TENANT, KEY).currentUsage()).isZero();
            liveUsage.set(1L);

            int admitted = 0;
            for (DefaultTenantQuotaService instance : List.of(instanceA, instanceB)) {
                try {
                    instance.reserve(TENANT, KEY, 1L).commit();
                    admitted++;
                } catch (QuotaExceededException expected) {
                    // The shared counter refused the second contender.
                }
            }

            assertThat(admitted)
                    .as("only one of the two instances may take the last remaining unit")
                    .isEqualTo(1);
            JpaQuotaUsageCounterStore store = store(ctx);
            assertThat(store.currentUsage(TENANT, KEY.key()))
                    .as("the shared counter must end at the limit, never above it")
                    .isEqualTo(2L);
        });
    }

    @Test
    @DisplayName("a stale low cache cannot seed the shared counter below the live usage")
    void staleCache_cannotSeedCounterBelowLiveUsage() {
        runWithJpa(ctx -> {
            bindTenant();
            AtomicLong liveUsage = new AtomicLong(0L);
            DefaultTenantQuotaService instanceA = service(ctx, liveUsage, 1L);
            DefaultTenantQuotaService instanceB = service(ctx, liveUsage, 1L);

            // Both caches warm at zero, but the tenant is already at its limit of one.
            assertThat(instanceA.checkQuota(TENANT, KEY).currentUsage()).isZero();
            assertThat(instanceB.checkQuota(TENANT, KEY).currentUsage()).isZero();
            liveUsage.set(1L);

            assertThatThrownBy(() -> instanceA.reserve(TENANT, KEY, 1L))
                    .isInstanceOf(QuotaExceededException.class);
            assertThatThrownBy(() -> instanceB.reserve(TENANT, KEY, 1L))
                    .isInstanceOf(QuotaExceededException.class);

            assertThat(store(ctx).currentUsage(TENANT, KEY.key()))
                    .as("neither instance may admit past the limit, let alone seed the counter low")
                    .isEqualTo(1L);
        });
    }

    // -------------------------------------------------------------------------
    // Support
    // -------------------------------------------------------------------------

    private static void bindTenant() {
        TenantContext.set(TenantDetails.builder(TENANT)
                .plan(TenantPlan.FREE).status(TenantStatus.ACTIVE).build());
    }

    private static JpaQuotaUsageCounterStore store(ApplicationContext ctx) {
        TenantQuotaUsageRepository repository = HolonSaasRepositoryFactory.create(
                TenantQuotaUsageRepository.class, ctx.getBean(EntityManagerFactory.class), ctx);
        return new JpaQuotaUsageCounterStore(repository,
                SharedEntityManagerCreator.createSharedEntityManager(ctx.getBean(EntityManagerFactory.class)),
                ctx.getBean(PlatformTransactionManager.class));
    }

    private static DefaultTenantQuotaService service(ApplicationContext ctx,
                                                     AtomicLong liveUsage, long limit) {
        QuotaUsageProvider provider = new QuotaUsageProvider() {
            @Override public boolean supports(QuotaKey key) {
                return KEY.key().equals(key.key());
            }
            @Override public long getCurrentUsage(String tenantId, QuotaKey key) {
                return liveUsage.get();
            }
        };
        // Each service gets its own repository/store handle over the shared database, mirroring
        // two application instances rather than two beans in one context.
        DefaultTenantQuotaService service = new DefaultTenantQuotaService(List.of(provider),
                true, 60_000L, QuotaEnforcementPolicy.strict(), store(ctx), QuotaMetricsRecorder.noop());
        service.registerQuota(QuotaDefinition.builder(KEY)
                .limit(TenantPlan.FREE, limit)
                .build());
        return service;
    }

    private static void runWithJpa(Consumer<ApplicationContext> assertions) {
        String jdbcUrl = "jdbc:h2:mem:quota-cross-instance-" + UUID.randomUUID()
                + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000";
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
}

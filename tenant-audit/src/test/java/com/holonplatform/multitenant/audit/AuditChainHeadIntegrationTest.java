package com.holonplatform.multitenant.audit;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.audit.config.TenantAuditAutoConfiguration;
import com.holonplatform.multitenant.audit.internal.AuditEntryDatastoreHelper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Integration tests for the per-tenant audit chain head against a real H2 database and the real
 * Hibernate/Holon Datastore/Spring transaction stack — the only way to exercise the pessimistic
 * row lock that serialises audit writes per tenant.
 *
 * <p>The schema is created with the exact DDL of the bundle's tenant migrations ({@code V1.1} +
 * {@code V1.6} for {@code audit_entries}, {@code V1.7} for {@code tenant_audit_chain_head}),
 * because the Holon JPA EntityManagerFactory used here does not honour
 * {@code spring.jpa.hibernate.ddl-auto}; creating it by hand also proves the entity mappings
 * match the migration columns.
 */
class AuditChainHeadIntegrationTest {

    private static final String TENANT = "acme";

    // ── Concurrency ────────────────────────────────────────────────────────────

    @Test
    void concurrentWriters_produceOneVerifiableChain() {
        withAuditStack(stack -> {
            int threads = 8;
            int entriesPerThread = 5;
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>();
            try {
                for (int thread = 0; thread < threads; thread++) {
                    final int worker = thread;
                    futures.add(pool.submit(() -> {
                        TenantContext.set(tenant(TENANT));
                        try {
                            start.await();
                            for (int i = 0; i < entriesPerThread; i++) {
                                stack.auditService().log(
                                        millisEntry(AuditAction.LOGIN, "worker-" + worker + "-" + i));
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException("interrupted before writing", e);
                        } finally {
                            TenantContext.clear();
                        }
                        return null;
                    }));
                }
                start.countDown();
                awaitAll(futures);
            } finally {
                pool.shutdownNow();
            }

            TenantContext.set(tenant(TENANT));
            try {
                AuditIntegrityVerification verification = stack.integrityService().verify(TENANT);
                assertThat(verification.valid())
                        .as("reason: %s", verification.reason())
                        .isTrue();
                assertThat(verification.entriesScanned()).isEqualTo(threads * entriesPerThread);
                assertThat(verification.hashedEntries()).isEqualTo(threads * entriesPerThread);
                assertThat(verification.unhashedEntries()).isZero();
                assertThat(verification.firstInvalidEntryId()).isNull();
                assertThat(stack.auditService().count(TENANT)).isEqualTo(threads * entriesPerThread);
            } finally {
                TenantContext.clear();
            }
        });
    }

    private static void awaitAll(List<Future<?>> futures) {
        for (Future<?> future : futures) {
            try {
                future.get(60, TimeUnit.SECONDS);
            } catch (ExecutionException e) {
                throw new AssertionError("a concurrent audit write failed", e.getCause());
            } catch (TimeoutException e) {
                throw new AssertionError("concurrent audit writes timed out", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while waiting for audit writers", e);
            }
        }
    }

    // ── Single writer ──────────────────────────────────────────────────────────

    @Test
    void singleWriter_chainsEntriesAndAdvancesTheHead() {
        withAuditStack(stack -> {
            TenantContext.set(tenant(TENANT));
            try {
                AuditEntry first = millisEntry(AuditAction.LOGIN, "first");
                AuditEntry second = millisEntry(AuditAction.LOGIN, "second");
                AuditEntry third = millisEntry(AuditAction.LOGIN, "third");

                stack.auditService().log(first);
                stack.auditService().log(second);
                stack.auditService().log(third);

                assertThat(first.getPreviousHash()).isEqualTo(AuditHashChain.GENESIS);
                assertThat(second.getPreviousHash()).isEqualTo(first.getEntryHash());
                assertThat(third.getPreviousHash()).isEqualTo(second.getEntryHash());
                assertThat(AuditHashChain.matches(first)).isTrue();
                assertThat(chainHeadHash(stack.dataSource(), TENANT)).isEqualTo(third.getEntryHash());

                AuditIntegrityVerification verification = stack.integrityService().verify(TENANT);
                assertThat(verification.valid()).isTrue();
                assertThat(verification.chainStartPreviousHash()).isEqualTo(AuditHashChain.GENESIS);
                assertThat(verification.hashedEntries()).isEqualTo(3);
            } finally {
                TenantContext.clear();
            }
        });
    }

    // ── Legacy rows and seeding ────────────────────────────────────────────────

    @Test
    void legacyTenantWithUnhashedRows_keepsTheNewChainIntact() {
        withAuditStack(stack -> {
            new TransactionTemplate(stack.transactionManager()).executeWithoutResult(status ->
                    stack.datastoreHelper().save(legacyEntry("written before hash-chaining")));

            TenantContext.set(tenant(TENANT));
            try {
                AuditEntry next = millisEntry(AuditAction.LOGIN, "after upgrade");
                stack.auditService().log(next);

                assertThat(next.getPreviousHash()).isEqualTo(AuditHashChain.GENESIS);

                AuditIntegrityVerification verification = stack.integrityService().verify(TENANT);
                assertThat(verification.entriesScanned()).isEqualTo(2);
                assertThat(verification.hashedEntries()).isEqualTo(1);
                assertThat(verification.unhashedEntries()).isEqualTo(1);
                assertThat(verification.firstInvalidEntryId()).isNull();
                assertThat(verification.reason()).contains("predate");
                assertThat(verification.chainStartPreviousHash()).isEqualTo(AuditHashChain.GENESIS);
            } finally {
                TenantContext.clear();
            }
        });
    }

    @Test
    void existingHashedChainWithoutHeadRow_continuesFromItsLatestHash() {
        withAuditStack(stack -> {
            AuditEntry existing = millisEntry(AuditAction.LOGIN, "written before the chain head existed");
            existing.setPreviousHash(AuditHashChain.GENESIS);
            existing.setEntryHash(AuditHashChain.computeHash(existing, AuditHashChain.GENESIS));
            new TransactionTemplate(stack.transactionManager()).executeWithoutResult(status ->
                    stack.datastoreHelper().save(existing));

            TenantContext.set(tenant(TENANT));
            try {
                AuditEntry next = millisEntry(AuditAction.LOGIN, "written after the upgrade");
                stack.auditService().log(next);

                assertThat(next.getPreviousHash()).isEqualTo(existing.getEntryHash());
                assertThat(chainHeadHash(stack.dataSource(), TENANT)).isEqualTo(next.getEntryHash());

                AuditIntegrityVerification verification = stack.integrityService().verify(TENANT);
                assertThat(verification.valid()).isTrue();
                assertThat(verification.hashedEntries()).isEqualTo(2);
            } finally {
                TenantContext.clear();
            }
        });
    }

    // ── Tamper detection ───────────────────────────────────────────────────────

    @Test
    void tamperedRow_isStillDetected() {
        withAuditStack(stack -> {
            TenantContext.set(tenant(TENANT));
            try {
                stack.auditService().log(millisEntry(AuditAction.LOGIN, "first"));
                stack.auditService().log(millisEntry(AuditAction.LOGIN, "second"));

                // An attacker rewrites a stored row directly in the database.
                try (Connection connection = stack.dataSource().getConnection();
                     Statement statement = connection.createStatement()) {
                    statement.executeUpdate("UPDATE audit_entries SET actor = 'mallory'");
                } catch (SQLException e) {
                    throw new IllegalStateException("Could not rewrite the stored audit row", e);
                }

                AuditIntegrityVerification verification = stack.integrityService().verify(TENANT);
                assertThat(verification.valid()).isFalse();
                assertThat(verification.reason()).contains("does not match its contents");
                assertThat(verification.firstInvalidEntryId()).isNotNull();
            } finally {
                TenantContext.clear();
            }
        });
    }

    // ── Full erasure ───────────────────────────────────────────────────────────

    @Test
    void deleteAll_alsoClearsTheChainHead() {
        withAuditStack(stack -> {
            TenantContext.set(tenant(TENANT));
            try {
                stack.auditService().log(millisEntry(AuditAction.LOGIN, "first"));
                stack.auditService().deleteAll(TENANT);

                AuditEntry afterErasure = millisEntry(AuditAction.LOGIN, "after erasure");
                stack.auditService().log(afterErasure);

                assertThat(afterErasure.getPreviousHash()).isEqualTo(AuditHashChain.GENESIS);
                assertThat(stack.integrityService().verify(TENANT).valid()).isTrue();
            } finally {
                TenantContext.clear();
            }
        });
    }

    // ── CRITICAL alerting after commit ─────────────────────────────────────────

    @Test
    void committedCriticalEntry_alertsOnlyAfterTheTransactionCommits() {
        withAuditStack(stack -> {
            TenantContext.set(tenant(TENANT));
            try {
                AuditEntry entry = millisEntry(AuditAction.API_KEY_CREATED, "critical", AuditSeverity.CRITICAL);

                new TransactionTemplate(stack.transactionManager()).executeWithoutResult(status -> {
                    stack.auditService().log(entry);
                    // Still inside the transaction: nothing may be delivered yet.
                    assertThat(stack.notifier().entries()).isEmpty();
                });

                assertThat(stack.notifier().entries()).containsExactly(entry);
            } finally {
                TenantContext.clear();
            }
        });
    }

    @Test
    void rolledBackCriticalEntry_doesNotNotifyAndLeavesNoRow() {
        withAuditStack(stack -> {
            TenantContext.set(tenant(TENANT));
            try {
                assertThatThrownBy(() -> new TransactionTemplate(stack.transactionManager())
                        .executeWithoutResult(status -> {
                            stack.auditService().log(millisEntry(
                                    AuditAction.API_KEY_CREATED, "rolled back", AuditSeverity.CRITICAL));
                            throw new IllegalStateException("business failure");
                        }))
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessage("business failure");

                assertThat(stack.notifier().entries()).isEmpty();
                assertThat(stack.auditService().count(TENANT)).isZero();
            } finally {
                TenantContext.clear();
            }
        });
    }

    // ── Harness ────────────────────────────────────────────────────────────────

    private static void withAuditStack(Consumer<Stack> testBody) {
        String jdbcUrl = "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=30000";
        SimpleDriverDataSource dataSource = new SimpleDriverDataSource();
        dataSource.setDriverClass(org.h2.Driver.class);
        dataSource.setUrl(jdbcUrl);
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        createAuditSchema(dataSource);

        RecordingCriticalAuditNotifier notifier = new RecordingCriticalAuditNotifier();

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        com.holonplatform.jpa.spring.boot.JpaAutoConfiguration.class,
                        com.holonplatform.jpa.spring.boot.JpaDatastoreAutoConfiguration.class,
                        HibernateJpaAutoConfiguration.class,
                        TransactionAutoConfiguration.class,
                        AopAutoConfiguration.class,
                        TenantAuditAutoConfiguration.class))
                .withUserConfiguration(EntityScanConfig.class)
                .withBean(DataSource.class, () -> dataSource)
                .withBean(CriticalAuditNotifier.class, () -> notifier)
                .withPropertyValues(
                        "spring.jpa.hibernate.ddl-auto=none",
                        "spring.jpa.open-in-view=false",
                        "spring.jpa.properties.jakarta.persistence.validation.mode=none",
                        "spring.jpa.properties.hibernate.integration.beanvalidation=false")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    testBody.accept(new Stack(
                            ctx.getBean(TenantAuditService.class),
                            ctx.getBean(AuditIntegrityService.class),
                            ctx.getBean(AuditEntryDatastoreHelper.class),
                            ctx.getBean(PlatformTransactionManager.class),
                            notifier,
                            dataSource));
                });
    }

    /**
     * Creates the audit tables with the exact column list of the bundled tenant migrations:
     * {@code audit_entries} from V1.1 + V1.6 and {@code tenant_audit_chain_head} from V1.7.
     */
    private static void createAuditSchema(DataSource dataSource) {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE audit_entries ("
                    + "id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, "
                    + "tenant_id VARCHAR(255) NOT NULL, "
                    + "action VARCHAR(255) NOT NULL, "
                    + "actor VARCHAR(255) NOT NULL, "
                    + "resource_type VARCHAR(100), "
                    + "resource_id VARCHAR(255), "
                    + "description TEXT, "
                    + "ip_address VARCHAR(100), "
                    + "severity VARCHAR(255) NOT NULL, "
                    + "created_at TIMESTAMP NOT NULL, "
                    + "previous_hash VARCHAR(64), "
                    + "entry_hash VARCHAR(64))");
            statement.execute("CREATE TABLE tenant_audit_chain_head ("
                    + "tenant_id VARCHAR(255) NOT NULL PRIMARY KEY, "
                    + "last_entry_hash VARCHAR(64) NOT NULL, "
                    + "updated_at TIMESTAMP NOT NULL)");
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to create the audit test schema", e);
        }
    }

    private static String chainHeadHash(DataSource dataSource, String tenantId) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT last_entry_hash FROM tenant_audit_chain_head WHERE tenant_id = ?")) {
            statement.setString(1, tenantId);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read the audit chain head", e);
        }
    }

    private static TenantDetails tenant(String tenantId) {
        return TenantDetails.builder(tenantId).plan(TenantPlan.FREE).status(TenantStatus.ACTIVE).build();
    }

    private static AuditEntry millisEntry(AuditAction action, String description) {
        return millisEntry(action, description, AuditSeverity.INFO);
    }

    private static AuditEntry millisEntry(AuditAction action, String description, AuditSeverity severity) {
        AuditEntry entry = AuditEntry.builder(TENANT, action)
                .actor("alice")
                .description(description)
                .severity(severity)
                .build();
        // H2 TIMESTAMP is microsecond-precision; hashing works on millisecond-truncated
        // timestamps. Truncating before the round-trip keeps the stored digits identical to the
        // hashed ones instead of depending on the JVM clock resolution.
        entry.setCreatedAt(entry.getCreatedAt().truncatedTo(ChronoUnit.MILLIS));
        return entry;
    }

    private static AuditEntry legacyEntry(String description) {
        AuditEntry entry = AuditEntry.builder(TENANT, AuditAction.LOGIN)
                .actor("legacy")
                .description(description)
                .severity(AuditSeverity.INFO)
                .build();
        entry.setCreatedAt(entry.getCreatedAt().truncatedTo(ChronoUnit.MILLIS));
        return entry;
    }

    @EntityScan("com.holonplatform.multitenant.audit")
    static class EntityScanConfig {
    }

    private record Stack(TenantAuditService auditService,
                         AuditIntegrityService integrityService,
                         AuditEntryDatastoreHelper datastoreHelper,
                         PlatformTransactionManager transactionManager,
                         RecordingCriticalAuditNotifier notifier,
                         DataSource dataSource) {
    }

    private static final class RecordingCriticalAuditNotifier implements CriticalAuditNotifier {

        private final List<AuditEntry> entries = new CopyOnWriteArrayList<>();

        @Override
        public void onCriticalEntry(AuditEntry entry) {
            entries.add(entry);
        }

        List<AuditEntry> entries() {
            return List.copyOf(entries);
        }
    }
}

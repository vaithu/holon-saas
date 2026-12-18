package com.holonplatform.multitenant.quotas;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.quotas.exception.QuotaExceededException;
import com.holonplatform.multitenant.quotas.internal.DefaultTenantQuotaService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.*;

/**
 * Tests for the atomic reserve/commit/release path of {@link DefaultTenantQuotaService}.
 */
class DefaultTenantQuotaServiceReservationTest {

    private static final String TENANT = "acme";

    private final AtomicLong created = new AtomicLong();

    private final DefaultTenantQuotaService service = newService();

    private DefaultTenantQuotaService newService() {
        QuotaUsageProvider provider = new QuotaUsageProvider() {
            @Override public boolean supports(QuotaKey key) {
                return QuotaKeys.MAX_USERS.key().equals(key.key());
            }
            @Override public long getCurrentUsage(String tenantId, QuotaKey key) {
                return created.get();
            }
        };
        DefaultTenantQuotaService svc = new DefaultTenantQuotaService(List.of(provider));
        svc.registerQuota(QuotaDefinition.builder(QuotaKeys.MAX_USERS)
                .limit(TenantPlan.FREE, 5L)
                .limit(TenantPlan.STARTER, 10L)
                .build());
        return svc;
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        created.set(0L);
    }

    private void bindTenant(TenantPlan plan) {
        TenantContext.set(TenantDetails.builder(TENANT)
                .plan(plan).status(TenantStatus.ACTIVE).build());
    }

    @Test
    @DisplayName("reserve counts in-flight units, so concurrent callers cannot all pass at limit-1")
    void reserve_countsInFlightUnits() {
        bindTenant(TenantPlan.FREE); // limit 5

        // 5 reservations held open — nothing written yet, so the usage provider still says 0
        List<QuotaReservation> held = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            held.add(service.reserve(TENANT, QuotaKeys.MAX_USERS));
        }

        assertThatExceptionOfType(QuotaExceededException.class)
                .isThrownBy(() -> service.reserve(TENANT, QuotaKeys.MAX_USERS))
                .satisfies(ex -> assertThat(ex.getLimit()).isEqualTo(5L));

        held.forEach(QuotaReservation::release);
        assertThatCode(() -> service.reserve(TENANT, QuotaKeys.MAX_USERS))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("checkQuota sees the in-flight units too")
    void checkQuota_seesInFlightUnits() {
        bindTenant(TenantPlan.FREE);
        for (int i = 0; i < 4; i++) {
            service.reserve(TENANT, QuotaKeys.MAX_USERS);
        }

        QuotaCheckResult result = service.checkQuota(TENANT, QuotaKeys.MAX_USERS);

        assertThat(result.currentUsage()).isEqualTo(4L);
        assertThat(result.remaining()).isEqualTo(1L);
        assertThat(result.exceeded()).isFalse();
    }

    @Test
    @DisplayName("commit keeps the unit and evicts the cached usage so the next check is exact")
    void commit_evictsCachedUsage() {
        bindTenant(TenantPlan.FREE);

        // Warm the cache with usage=0
        assertThat(service.checkQuota(TENANT, QuotaKeys.MAX_USERS).currentUsage()).isZero();

        QuotaReservation reservation = service.reserve(TENANT, QuotaKeys.MAX_USERS);
        created.incrementAndGet(); // the write that the reservation authorised
        reservation.commit();

        assertThat(reservation.isCommitted()).isTrue();
        assertThat(service.checkQuota(TENANT, QuotaKeys.MAX_USERS).currentUsage()).isEqualTo(1L);
    }

    @Test
    @DisplayName("admission reads the live usage, so a warm stale cache cannot admit past the limit")
    void reserve_ignoresStaleCachedUsage() {
        bindTenant(TenantPlan.FREE); // limit 5
        // Warm the read cache at usage=0, then the real usage reaches the limit.
        assertThat(service.checkQuota(TENANT, QuotaKeys.MAX_USERS).currentUsage()).isZero();
        created.set(5L);

        assertThatExceptionOfType(QuotaExceededException.class)
                .isThrownBy(() -> service.reserve(TENANT, QuotaKeys.MAX_USERS));
    }

    @Test
    @DisplayName("release returns the unit without touching the usage count")
    void release_returnsUnit() {
        bindTenant(TenantPlan.FREE);

        QuotaReservation reservation = service.reserve(TENANT, QuotaKeys.MAX_USERS);
        reservation.close(); // never committed

        assertThat(reservation.isCommitted()).isFalse();
        assertThat(service.checkQuota(TENANT, QuotaKeys.MAX_USERS).currentUsage()).isZero();
    }

    @Test
    @DisplayName("commit and release are idempotent")
    void commitAndRelease_areIdempotent() {
        bindTenant(TenantPlan.FREE);
        QuotaReservation reservation = service.reserve(TENANT, QuotaKeys.MAX_USERS);

        reservation.commit();
        reservation.commit();
        reservation.release(); // no-op after commit

        assertThat(reservation.isCommitted()).isTrue();
        assertThat(service.checkQuota(TENANT, QuotaKeys.MAX_USERS).currentUsage()).isZero();
    }

    @Test
    @DisplayName("units > 1 are reserved against the limit")
    void reserve_multipleUnits() {
        bindTenant(TenantPlan.FREE); // limit 5

        QuotaReservation four = service.reserve(TENANT, QuotaKeys.MAX_USERS, 4L);
        assertThat(four.units()).isEqualTo(4L);

        assertThatExceptionOfType(QuotaExceededException.class)
                .isThrownBy(() -> service.reserve(TENANT, QuotaKeys.MAX_USERS, 2L));
        assertThatCode(() -> service.reserve(TENANT, QuotaKeys.MAX_USERS, 1L))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("reserve rejects a non-positive unit count")
    void reserve_rejectsNonPositiveUnits() {
        bindTenant(TenantPlan.FREE);

        assertThatIllegalArgumentException()
                .isThrownBy(() -> service.reserve(TENANT, QuotaKeys.MAX_USERS, 0L));
    }

    @Test
    @DisplayName("N concurrent creates cannot exceed the limit (the count-then-proceed race)")
    void concurrentReservations_neverExceedTheLimit() throws Exception {
        final int limit = 5;
        final int threads = 32;
        final DefaultTenantQuotaService svc = newService(); // FREE limit = 5
        final AtomicInteger admitted = new AtomicInteger();
        final CyclicBarrier start = new CyclicBarrier(threads);

        // All threads share the same tenant context binding on their own threads.
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    TenantContext.set(TenantDetails.builder(TENANT)
                            .plan(TenantPlan.FREE).status(TenantStatus.ACTIVE).build());
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        QuotaReservation reservation = svc.reserve(TENANT, QuotaKeys.MAX_USERS);
                        try {
                            // The "insert": the usage provider counts it once it has happened.
                            created.incrementAndGet();
                            admitted.incrementAndGet();
                            reservation.commit();
                        } finally {
                            reservation.close();
                        }
                    } catch (QuotaExceededException refused) {
                        assertThat(refused.getLimit()).isEqualTo(limit);
                    } catch (InterruptedException | BrokenBarrierException | TimeoutException e) {
                        // Surface through Future#get rather than silently skipping a thread.
                        if (e instanceof InterruptedException) {
                            Thread.currentThread().interrupt();
                        }
                        throw new AssertionError("worker failed before reserving", e);
                    } finally {
                        TenantContext.clear();
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(admitted.get()).isEqualTo(limit);
        assertThat(created.get()).isEqualTo(limit);
    }

    @Test
    @DisplayName("concurrent releases give their units back exactly once")
    void concurrentReleases_restoreCapacity() throws Exception {
        final int limit = 5;
        final int threads = 40;
        final DefaultTenantQuotaService svc = newService();
        final AtomicInteger held = new AtomicInteger();
        final CyclicBarrier start = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    TenantContext.set(TenantDetails.builder(TENANT)
                            .plan(TenantPlan.FREE).status(TenantStatus.ACTIVE).build());
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        QuotaReservation reservation = svc.reserve(TENANT, QuotaKeys.MAX_USERS);
                        held.incrementAndGet();
                        reservation.release();
                        reservation.close(); // second release must be a no-op
                    } catch (QuotaExceededException ignored) {
                        // expected once the limit is reached
                    } catch (InterruptedException | BrokenBarrierException | TimeoutException e) {
                        if (e instanceof InterruptedException) {
                            Thread.currentThread().interrupt();
                        }
                        throw new AssertionError("worker failed before reserving", e);
                    } finally {
                        TenantContext.clear();
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        // Each thread reserves and releases immediately, so any number of threads may legitimately
        // be admitted over time — the invariant is that every released unit came back exactly once.
        assertThat(held.get()).isBetween(1, threads);

        // Nothing was committed and nothing may still be held: the whole limit is available again,
        // and the unit beyond it is refused (a leaked in-flight unit would show up here).
        TenantContext.set(TenantDetails.builder(TENANT)
                .plan(TenantPlan.FREE).status(TenantStatus.ACTIVE).build());
        List<QuotaReservation> restored = new ArrayList<>();
        assertThatCode(() -> {
            for (int i = 0; i < limit; i++) {
                restored.add(svc.reserve(TENANT, QuotaKeys.MAX_USERS));
            }
        }).doesNotThrowAnyException();
        assertThatExceptionOfType(QuotaExceededException.class)
                .isThrownBy(() -> svc.reserve(TENANT, QuotaKeys.MAX_USERS));
        restored.forEach(QuotaReservation::release);
    }
}

package com.holonplatform.multitenant.quotas.internal;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

/**
 * Spring Data JPA repository for the tenant-schema {@code tenant_quota_usage} counters.
 *
 * <h2>Why Spring Data JPA instead of a Holon {@code BeanDatastoreHelper}</h2>
 * <p>The admission decision has to be <em>one conditional statement</em>: an {@code UPDATE} that
 * increments only when the row still fits the limit, so two instances racing for the last unit
 * produce one update of 1 and one of 0 — never two admissions. A bean-to-entity datastore cannot
 * express that guard (it reads, then writes), so the guarded operations are declared here as
 * {@code @Modifying @Query} statements, exactly as the JDBC implementation issued them.
 *
 * <h2>Transaction and tenant routing</h2>
 * <p>Every method owns a {@code REQUIRES_NEW} transaction, reproducing the JDBC
 * implementation's auto-commit behaviour: each statement commits (or rolls back) on its own, and
 * a constraint violation during lazy seeding cannot mark a caller's transaction rollback-only. It
 * also guarantees the connection is checked out while the caller's {@code TenantContext} is
 * still in effect, so the counters stay in the tenant's schema. No platform scope is opened here
 * except by the health probe in {@link JpaQuotaUsageCounterStore#isReachable()}.
 *
 * @since 1.1.0
 */
public interface TenantQuotaUsageRepository extends JpaRepository<TenantQuotaUsageEntity, TenantQuotaUsageId> {

    /**
     * Inserts the seed row for a counter. The composite primary key is the arbiter: when another
     * instance seeded the same pair first, the database rejects the insert and Spring translates
     * the failure to a {@code DataIntegrityViolationException}, which the caller swallows as
     * "the row is already there".
     *
     * <p>Native query because JPQL has no {@code INSERT} statement.
     */
    @Modifying
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query(value = "INSERT INTO tenant_quota_usage (tenant_id, quota_key, used_units, updated_at) "
            + "VALUES (:tenantId, :quotaKey, :usedUnits, :updatedAt)", nativeQuery = true)
    int insertIfAbsent(@Param("tenantId") String tenantId,
                       @Param("quotaKey") String quotaKey,
                       @Param("usedUnits") long usedUnits,
                       @Param("updatedAt") Instant updatedAt);

    /**
     * Increments an unlimited counter. Counting still happens so reconciliation and metrics see
     * the usage.
     */
    @Modifying
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query("UPDATE tenantquotausage u SET u.usedUnits = u.usedUnits + :units, u.updatedAt = :now "
            + "WHERE u.tenantId = :tenantId AND u.quotaKey = :quotaKey")
    int incrementUnlimited(@Param("tenantId") String tenantId,
                           @Param("quotaKey") String quotaKey,
                           @Param("units") long units,
                           @Param("now") Instant now);

    /**
     * The atomic admission arbiter: increments only when the new total still fits {@code limit},
     * evaluated by the database as part of the same statement.
     *
     * @return 1 when admitted, 0 when the limit would be exceeded
     */
    @Modifying
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query("UPDATE tenantquotausage u SET u.usedUnits = u.usedUnits + :units, u.updatedAt = :now "
            + "WHERE u.tenantId = :tenantId AND u.quotaKey = :quotaKey AND u.usedUnits + :units <= :limit")
    int incrementGuarded(@Param("tenantId") String tenantId,
                         @Param("quotaKey") String quotaKey,
                         @Param("units") long units,
                         @Param("limit") long limit,
                         @Param("now") Instant now);

    /**
     * Gives reserved units back, flooring the counter at zero in the same statement.
     */
    @Modifying
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query("UPDATE tenantquotausage u SET u.usedUnits = CASE WHEN u.usedUnits >= :units "
            + "THEN u.usedUnits - :units ELSE 0 END, u.updatedAt = :now "
            + "WHERE u.tenantId = :tenantId AND u.quotaKey = :quotaKey")
    int releaseUnits(@Param("tenantId") String tenantId,
                     @Param("quotaKey") String quotaKey,
                     @Param("units") long units,
                     @Param("now") Instant now);

    /**
     * Overwrites the counter with an authoritative value (drift repair).
     *
     * @return 1 when the row existed and was updated, 0 when no row exists yet
     */
    @Modifying
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query("UPDATE tenantquotausage u SET u.usedUnits = :usedUnits, u.updatedAt = :now "
            + "WHERE u.tenantId = :tenantId AND u.quotaKey = :quotaKey")
    int resetUsedUnits(@Param("tenantId") String tenantId,
                       @Param("quotaKey") String quotaKey,
                       @Param("usedUnits") long usedUnits,
                       @Param("now") Instant now);

    /**
     * Reads the stored counter; empty when the counter row does not exist yet.
     */
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    @Query("SELECT u.usedUnits FROM tenantquotausage u "
            + "WHERE u.tenantId = :tenantId AND u.quotaKey = :quotaKey")
    Optional<Long> findUsedUnits(@Param("tenantId") String tenantId, @Param("quotaKey") String quotaKey);

    /**
     * Trivial connectivity probe used by the health indicator. A native {@code SELECT 1} works in
     * both supported databases and touches no table, so it can run in platform scope (where the
     * counter tables do not exist) and still answer "is the database reachable".
     */
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    @Query(value = "SELECT 1", nativeQuery = true)
    Integer probe();
}

package com.holonplatform.multitenant.demo.account;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

/**
 * Spring Data JPA repository over the platform-schema {@code demo_account} table.
 *
 * <h2>Why every method owns a {@code REQUIRES_NEW} transaction</h2>
 * <p>The table lives in the platform schema, but the application has a single JPA persistence unit
 * built on the tenant-aware DataSource. Under the default {@code REQUIRED} propagation a call made
 * while a tenant-bound transaction was already open would join that transaction and reuse the
 * tenant's connection, sending the query to {@code tenant_<id>.demo_account}. Starting each call
 * in its own transaction — combined with {@code TenantContext.callInPlatformScope} in
 * {@link PlatformAccountStore} — guarantees the connection is checked out while the platform-scope
 * marker is active, so the statement lands in the platform schema.
 *
 * <p>The operations are declared as {@code @Modifying @Query} statements rather than entity
 * save/merge so each one is a single statement with no read-then-write window (in particular the
 * insert's primary-key rejection is what makes {@code create} atomic).
 */
public interface PlatformAccountRepository extends JpaRepository<PlatformAccount, PlatformAccountId> {

    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    boolean existsByTenantIdAndEmail(String tenantId, String email);

    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    @Query("SELECT a.passwordHash FROM platformaccount a WHERE a.tenantId = :tenantId AND a.email = :email")
    Optional<String> findPasswordHash(@Param("tenantId") String tenantId, @Param("email") String email);

    @Modifying
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query("UPDATE platformaccount a SET a.passwordHash = :passwordHash "
            + "WHERE a.tenantId = :tenantId AND a.email = :email")
    int updatePassword(@Param("tenantId") String tenantId,
                       @Param("email") String email,
                       @Param("passwordHash") String passwordHash);

    /**
     * Single-statement insert; the composite primary key is the arbiter and rejects a duplicate
     * account with a {@code DataIntegrityViolationException}.
     */
    @Modifying
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query(value = "INSERT INTO demo_account (tenant_id, email, password_hash, created_at) "
            + "VALUES (:tenantId, :email, :passwordHash, :createdAt)", nativeQuery = true)
    int insertAccount(@Param("tenantId") String tenantId,
                      @Param("email") String email,
                      @Param("passwordHash") String passwordHash,
                      @Param("createdAt") Instant createdAt);
}

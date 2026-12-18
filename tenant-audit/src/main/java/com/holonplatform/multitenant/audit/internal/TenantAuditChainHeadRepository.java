package com.holonplatform.multitenant.audit.internal;

import com.holonplatform.multitenant.audit.TenantAuditChainHead;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/**
 * Spring Data JPA access to {@link TenantAuditChainHead}.
 *
 * <p>This is the one part of audit persistence that deliberately does not go through Holon's
 * Datastore: {@code BeanDatastoreHelper} cannot express a locking read, and serialising concurrent
 * writers per tenant is exactly what the chain head is for. The repository proxy is built
 * programmatically by {@code TenantAuditAutoConfiguration} through
 * {@code HolonSaasRepositoryFactory}, so no {@code @EnableJpaRepositories} scan is required in a
 * consuming application.
 */
public interface TenantAuditChainHeadRepository extends JpaRepository<TenantAuditChainHead, String> {

    /**
     * Loads the tenant's chain head with a pessimistic write lock ({@code SELECT ... FOR UPDATE}).
     * The lock is held until the surrounding transaction completes, which is what serialises
     * concurrent audit writers for the same tenant.
     *
     * <p>{@code @Transactional} is declared explicitly (overriding Spring Data's
     * {@code readOnly = true} default for query methods) because PostgreSQL rejects
     * {@code SELECT ... FOR UPDATE} inside a read-only transaction if this method ever opens its
     * own transaction.
     *
     * @param tenantId the tenant; must not be null
     * @return the locked chain head, or empty when the tenant has none yet
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Transactional
    Optional<TenantAuditChainHead> findByTenantId(String tenantId);
}

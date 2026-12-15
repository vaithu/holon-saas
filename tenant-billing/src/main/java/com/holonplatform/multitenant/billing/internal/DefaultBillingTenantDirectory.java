package com.holonplatform.multitenant.billing.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.billing.schedule.BillingTenantDirectory;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;

import java.util.List;

/**
 * Default {@link BillingTenantDirectory} reading tenant ids from the platform {@code tenant}
 * table via JPQL, mirroring the pattern used by the WhatsApp housekeeping job.
 *
 * <p>When no {@link EntityManagerFactory} is available (for example a test context without JPA)
 * the directory is empty: the jobs then do nothing rather than falling back to a tenant-scoped
 * query (which would read the wrong schema).
 */
public class DefaultBillingTenantDirectory implements BillingTenantDirectory {

    /** May be {@code null} in a context without JPA — see the class Javadoc. */
    private final EntityManagerFactory entityManagerFactory;

    /**
     * @param entityManagerFactory the platform JPA factory, or {@code null} when the context has
     *                             none (the directory then enumerates no tenants)
     */
    public DefaultBillingTenantDirectory(EntityManagerFactory entityManagerFactory) {
        this.entityManagerFactory = entityManagerFactory;
    }

    @Override
    public List<TenantDetails> listTenants() {
        if (entityManagerFactory == null) {
            return List.of();
        }
        return TenantContext.callInPlatformScope(() -> {
            EntityManager entityManager = entityManagerFactory.createEntityManager();
            try {
                List<String> tenantIds = entityManager
                        .createQuery("select t.tenantId from tenantdetails t", String.class)
                        .getResultList();
                return tenantIds.stream()
                        .map(tenantId -> TenantDetails.builder(tenantId).build())
                        .toList();
            } finally {
                entityManager.close();
            }
        });
    }
}

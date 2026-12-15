package com.holonplatform.multitenant.onboarding.internal;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantDetailsRepository;
import com.holonplatform.multitenant.onboarding.exception.TenantAlreadyExistsException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.EntityTransaction;

import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Spring Data JPA-based helper for {@link TenantDetails} persistence.
 *
 * <p>Wraps a plain {@link TenantDetailsRepository} (a standard {@code JpaRepository}) rather
 * than Holon's {@code BeanDatastoreHelper} — see {@link TenantDetailsRepository}'s Javadoc for
 * the rationale. {@link #save(TenantDetails)} is a genuine upsert: {@code JpaRepository#save}
 * merges when the entity's {@code tenantId} primary key is already assigned (always true here,
 * since {@code tenantId} is a caller-supplied natural key, never generated), so it is safe to
 * call repeatedly for the same tenant — required by the onboarding workflow, which persists a
 * tenant once with {@code PROVISIONING} status and again with {@code ACTIVE} status.
 *
 * <p>{@link #insert(TenantDetails)} is the create-only counterpart used for the initial
 * {@code PROVISIONING} write. It performs a real JPA {@code persist} (through an
 * {@link EntityManagerFactory}-created {@link EntityManager}) and translates a constraint
 * violation into {@link TenantAlreadyExistsException}, making concurrent onboarding of the
 * same identifier atomic instead of an {@code exists()}-then-{@code save()} race.
 *
 * <p>Registered explicitly as a {@code @Bean} by
 * {@link com.holonplatform.multitenant.onboarding.config.TenantOnboardingAutoConfiguration}
 * rather than {@code @Component}-scanned — this class lives in an internal package outside
 * any consuming application's own base package, so component-scanning would never find it.
 */
public class TenantDetailsDatastoreHelper {

    private final TenantDetailsRepository repository;
    private final EntityManagerFactory entityManagerFactory;

    public TenantDetailsDatastoreHelper(TenantDetailsRepository repository) {
        this(repository, null);
    }

    /**
     * @param repository            Spring Data repository used for upserts/reads
     * @param entityManagerFactory  optional EMF used for the atomic create-only insert; when
     *                              null, {@link #insert(TenantDetails)} falls back to a
     *                              best-effort exists-then-save check
     */
    public TenantDetailsDatastoreHelper(TenantDetailsRepository repository,
                                        EntityManagerFactory entityManagerFactory) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        this.entityManagerFactory = entityManagerFactory;
    }

    /**
     * Persists (insert or update) the given tenant.
     *
     * @param tenant the tenant to save; must not be null
     * @return the saved tenant
     */
    public TenantDetails save(TenantDetails tenant) {
        return repository.save(tenant);
    }

    /**
     * Atomically inserts a new tenant, translating a primary-key/unique constraint violation
     * into {@link TenantAlreadyExistsException}.
     *
     * @param tenant the tenant to create; must not be null
     * @return the created tenant
     * @throws TenantAlreadyExistsException if the tenant already exists
     */
    public TenantDetails insert(TenantDetails tenant) {
        Objects.requireNonNull(tenant, "tenant must not be null");
        if (entityManagerFactory == null) {
            if (repository.existsById(tenant.tenantId())) {
                throw new TenantAlreadyExistsException(tenant.tenantId());
            }
            return repository.save(tenant);
        }
        EntityManager entityManager = entityManagerFactory.createEntityManager();
        EntityTransaction tx = entityManager.getTransaction();
        try {
            tx.begin();
            entityManager.persist(tenant);
            entityManager.flush();
            tx.commit();
            return tenant;
        } catch (RuntimeException ex) {
            if (tx.isActive()) {
                try {
                    tx.rollback();
                } catch (Exception rollbackEx) {
                    ex.addSuppressed(rollbackEx);
                }
            }
            if (isConstraintViolation(ex)) {
                throw new TenantAlreadyExistsException(tenant.tenantId());
            }
            throw ex;
        } finally {
            entityManager.close();
        }
    }

    /**
     * Loads a tenant by its unique identifier.
     *
     * @param tenantId the tenant ID; must not be null
     * @return the tenant details, or empty if not found
     */
    public Optional<TenantDetails> findById(String tenantId) {
        return repository.findById(tenantId);
    }

    /**
     * Returns all tenant records.
     */
    public List<TenantDetails> findAll() {
        return repository.findAll();
    }

    /**
     * Returns {@code true} if a tenant with the given ID already exists.
     *
     * @param tenantId the tenant ID; must not be null
     */
    public boolean exists(String tenantId) {
        return repository.existsById(tenantId);
    }

    /**
     * Removes a tenant record entirely. Used only to undo a {@code PROVISIONING} row whose
     * onboarding then failed — see {@code TenantRepository#deleteById}.
     *
     * @param tenantId the tenant ID; must not be null
     */
    public void deleteById(String tenantId) {
        repository.deleteById(tenantId);
    }

    private static boolean isConstraintViolation(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof SQLException sql) {
                String state = sql.getSQLState();
                if (state != null && state.startsWith("23")) {
                    return true;
                }
            }
            String simpleName = current.getClass().getSimpleName();
            if (simpleName.contains("ConstraintViolation")
                    || simpleName.contains("DataIntegrityViolation")
                    || simpleName.contains("DuplicateKey")) {
                return true;
            }
            String message = current.getMessage();
            if (message != null) {
                String lower = message.toLowerCase(java.util.Locale.ROOT);
                if (lower.contains("unique constraint") || lower.contains("primary key violation")
                        || lower.contains("duplicate key") || lower.contains("constraint violation")) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }
}

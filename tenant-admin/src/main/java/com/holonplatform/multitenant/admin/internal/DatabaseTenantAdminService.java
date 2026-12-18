package com.holonplatform.multitenant.admin.internal;

import com.holonplatform.multitenant.CachingTenantDetailsLoader;
import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.admin.service.TenantAdminAuthorizer;
import com.holonplatform.multitenant.admin.service.TenantAdminService;
import com.holonplatform.multitenant.admin.service.TenantDataPurger;
import com.holonplatform.multitenant.event.TenantStatusChangedEvent;
import com.holonplatform.multitenant.lifecycle.TenantCacheInvalidationPublisher;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleAttributes;
import com.holonplatform.multitenant.lifecycle.TenantSchemaCleanup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Holon Datastore-backed {@link TenantAdminService} implementation.
 *
 * <p>Persists tenant records to the relational database via
 * {@link TenantDetailsDatastoreHelper}, replacing the previous in-memory default. Unlike the
 * removed {@code InMemoryTenantAdminService}, this implementation does <strong>not</strong>
 * seed any sample data — production deployments start with an empty tenant table. A Holon
 * {@code Datastore} bean (e.g. via {@code holon-datastore-jpa}) must be configured for this
 * implementation to be usable.
 *
 * <h2>Authorization</h2>
 * <p>This is a platform-level service: every public method calls
 * {@link TenantAdminAuthorizer#authorize(String)} before reading or mutating the control-plane
 * tenant registry. The default authorizer is a fail-closed Spring Security check configured by
 * {@code holon.tenant.admin.required-role} (default {@code PLATFORM_ADMIN}).</p>
 *
 * <h2>Platform scope, and why the transaction is started inside it</h2>
 * <p>The {@code tenant} table lives in the platform schema, and tenant-data routes fail closed
 * when neither a tenant nor a platform scope is active. Every write here therefore runs inside
 * {@link TenantContext#callInPlatformScope(java.util.function.Supplier)}.
 *
 * <p>The transaction is started <em>inside</em> that scope rather than by a plain
 * {@code @Transactional} annotation on the method. A JPA transaction acquires its JDBC connection
 * when it <em>begins</em> — which for an annotated method is at the proxy, before the method body
 * runs — so an annotation combined with an in-body platform scope would ask the router for a
 * connection while no scope was active yet and fail with
 * {@code CannotCreateTransactionException ... No tenant context bound}. Starting the transaction
 * programmatically, after the scope is active, makes {@code TenantAdminService} usable as-is:
 * callers do not have to know about any of this.</p>
 *
 * <h2>Lifecycle</h2>
 * <ul>
 *   <li>{@link #suspend(String)} / {@link #activate(String)} persist the new status, then — after
 *       the transaction commits — evict cached tenant details and publish a
 *       {@link TenantStatusChangedEvent}. Nothing observers depend on is visible before commit.</li>
 *   <li>{@link #delete(String)} requires the tenant to already be in
 *       {@link TenantStatus#DELETED} state. Erasure participants run <strong>before</strong> the
 *       tenant registry row is deleted, inside the same platform-scope transaction: every
 *       {@link TenantDataPurger} that reports {@link TenantDataPurger#canPurge(String)} for the
 *       tenant (a bean that reports {@code false} is skipped, never invoked), then a
 *       {@link TenantSchemaCleanup} bean if present (which drops a schema-per-tenant schema and
 *       evicts its connection pool). A participant failure propagates and rolls the transaction
 *       back, so the row survives and the delete can be retried. Cache invalidation and the
 *       status event are still published only after commit.</li>
 *   <li>Deleting is refused (fail closed) when no capable {@link TenantDataPurger} and no
 *       {@link TenantSchemaCleanup} that can drop is available, because the tenant's data could
 *       not be erased
 *       and a tenant re-created with the same id would inherit it. The operator can either
 *       register a participant, use
 *       {@link com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingService#terminate}
 *       for a tracked offboarding, or set
 *       {@code holon.tenant.admin.delete-requires-erasure-participant=false} (unsafe: leaves
 *       tenant data behind with no signal).</li>
 * </ul>
 */
@Service
public class DatabaseTenantAdminService implements TenantAdminService {

    private static final Logger log = LoggerFactory.getLogger(DatabaseTenantAdminService.class);

    private final TenantDetailsDatastoreHelper datastoreHelper;
    private final Optional<TenantDetailsLoader> tenantDetailsLoader;
    private final TenantAdminAuthorizer authorizer;
    private final ApplicationEventPublisher eventPublisher;
    private final List<TenantDataPurger> purgers;
    /** {@code null} when no schema-per-tenant cleanup bean is available. */
    private final TenantSchemaCleanup schemaCleanup;
    /** Whether delete refuses to run when no participant could erase tenant data. */
    private final boolean deleteRequiresErasureParticipant;
    private final TenantCacheInvalidationPublisher invalidationPublisher;
    /** {@code null} when no transaction manager was supplied (unit tests): writes then run unwrapped. */
    private final TransactionTemplate transactionTemplate;

    /**
     * Backwards-compatible constructor.
     *
     * @deprecated Use the full constructor so the configured authorizer, event publisher and
     *             purge participants are supplied; this constructor uses the default Spring
     *             Security authorizer and an in-process no-op event publisher.
     */
    @Deprecated
    public DatabaseTenantAdminService(TenantDetailsDatastoreHelper datastoreHelper,
            Optional<TenantDetailsLoader> tenantDetailsLoader) {
        this(datastoreHelper, tenantDetailsLoader,
                new SpringSecurityTenantAdminAuthorizer(),
                event -> { },
                List.of(),
                null,
                null,
                null,
                true);
    }

    public DatabaseTenantAdminService(TenantDetailsDatastoreHelper datastoreHelper,
            Optional<TenantDetailsLoader> tenantDetailsLoader,
            TenantAdminAuthorizer authorizer,
            ApplicationEventPublisher eventPublisher,
            List<TenantDataPurger> purgers) {
        this(datastoreHelper, tenantDetailsLoader, authorizer, eventPublisher, purgers, null, null, null);
    }

    /**
     * Constructor without a cross-instance invalidation publisher (kept for source compatibility;
     * use the full constructor so other instances can evict their cached tenant details).
     */
    public DatabaseTenantAdminService(TenantDetailsDatastoreHelper datastoreHelper,
            Optional<TenantDetailsLoader> tenantDetailsLoader,
            TenantAdminAuthorizer authorizer,
            ApplicationEventPublisher eventPublisher,
            List<TenantDataPurger> purgers,
            PlatformTransactionManager transactionManager) {
        this(datastoreHelper, tenantDetailsLoader, authorizer, eventPublisher, purgers,
                transactionManager, null, null);
    }

    /**
     * Full constructor.
     *
     * @param transactionManager      used to run every write in a transaction that begins
     *                                <em>after</em> platform scope is active; {@code null} (unit
     *                                tests, or a context without JPA) runs the writes unwrapped
     * @param invalidationPublisher   cross-instance cache invalidation hook; {@code null} means
     *                                local-only eviction (no-op publisher)
     */
    public DatabaseTenantAdminService(TenantDetailsDatastoreHelper datastoreHelper,
            Optional<TenantDetailsLoader> tenantDetailsLoader,
            TenantAdminAuthorizer authorizer,
            ApplicationEventPublisher eventPublisher,
            List<TenantDataPurger> purgers,
            PlatformTransactionManager transactionManager,
            TenantCacheInvalidationPublisher invalidationPublisher) {
        this(datastoreHelper, tenantDetailsLoader, authorizer, eventPublisher, purgers,
                transactionManager, invalidationPublisher, null);
    }

    /**
     * Constructor that also accepts a schema-per-tenant cleanup participant. Delete stays
     * fail-closed (requires a purge participant unless the opt-out property is set).
     *
     * @param schemaCleanup optional schema drop/pool eviction participant; {@code null} means no
     *                      schema-per-tenant cleanup is available
     */
    public DatabaseTenantAdminService(TenantDetailsDatastoreHelper datastoreHelper,
            Optional<TenantDetailsLoader> tenantDetailsLoader,
            TenantAdminAuthorizer authorizer,
            ApplicationEventPublisher eventPublisher,
            List<TenantDataPurger> purgers,
            PlatformTransactionManager transactionManager,
            TenantCacheInvalidationPublisher invalidationPublisher,
            TenantSchemaCleanup schemaCleanup) {
        this(datastoreHelper, tenantDetailsLoader, authorizer, eventPublisher, purgers,
                transactionManager, invalidationPublisher, schemaCleanup, true);
    }

    /**
     * Full constructor.
     *
     * @param schemaCleanup                   optional schema drop/pool eviction participant;
     *                                        {@code null} means no schema-per-tenant cleanup is
     *                                        available
     * @param deleteRequiresErasureParticipant when {@code true} (fail-closed default), delete
     *                                        refuses to remove a tenant when neither a
     *                                        {@link TenantDataPurger} nor a
     *                                        {@link TenantSchemaCleanup} is available
     */
    public DatabaseTenantAdminService(TenantDetailsDatastoreHelper datastoreHelper,
            Optional<TenantDetailsLoader> tenantDetailsLoader,
            TenantAdminAuthorizer authorizer,
            ApplicationEventPublisher eventPublisher,
            List<TenantDataPurger> purgers,
            PlatformTransactionManager transactionManager,
            TenantCacheInvalidationPublisher invalidationPublisher,
            TenantSchemaCleanup schemaCleanup,
            boolean deleteRequiresErasureParticipant) {
        this.datastoreHelper = Objects.requireNonNull(datastoreHelper, "datastoreHelper must not be null");
        this.tenantDetailsLoader = Objects.requireNonNull(tenantDetailsLoader, "tenantDetailsLoader must not be null");
        this.authorizer = Objects.requireNonNull(authorizer, "authorizer must not be null");
        this.eventPublisher = Objects.requireNonNull(eventPublisher, "eventPublisher must not be null");
        this.purgers = purgers != null ? List.copyOf(purgers) : List.of();
        this.schemaCleanup = schemaCleanup;
        this.deleteRequiresErasureParticipant = deleteRequiresErasureParticipant;
        this.invalidationPublisher = invalidationPublisher != null
                ? invalidationPublisher
                : (tenantId, reason) -> { };
        this.transactionTemplate = transactionManager != null ? new TransactionTemplate(transactionManager) : null;
    }

    @Override
    public List<TenantDetails> findAll() {
        authorizer.authorize("findAll");
        return TenantContext.callInPlatformScope(datastoreHelper::findAll);
    }

    @Override
    public List<TenantDetails> search(String searchTerm) {
        authorizer.authorize("search");
        return TenantContext.callInPlatformScope(() ->
                searchTerm == null || searchTerm.isBlank()
                        ? datastoreHelper.findAll()
                        : datastoreHelper.search(searchTerm));
    }

    @Override
    public Optional<TenantDetails> findById(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        authorizer.authorize("findById");
        return TenantContext.callInPlatformScope(() -> datastoreHelper.findById(tenantId));
    }

    @Override
    public TenantDetails save(TenantDetails tenant) {
        Objects.requireNonNull(tenant, "tenant must not be null");
        authorizer.authorize("save");
        return inPlatformTransaction(() -> {
            // A tombstoned id belongs to a terminated tenant. Overwriting the record would
            // effectively let a newly created tenant inherit that id and whatever was left of
            // the old tenant, defeating the tombstone.
            Optional<TenantDetails> existing = datastoreHelper.findById(tenant.tenantId());
            if (existing.isPresent() && TenantLifecycleAttributes.isTombstoned(existing.get())) {
                throw new IllegalStateException("Tenant '" + tenant.tenantId()
                        + "' is tombstoned by a completed termination and cannot be overwritten");
            }
            TenantDetails saved = datastoreHelper.save(tenant);
            afterCommit(() -> {
                invalidateCache(saved.tenantId());
                publishInvalidation(saved.tenantId(), "saved");
            });
            return saved;
        });
    }

    @Override
    public void delete(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        authorizer.authorize("delete");
        inPlatformTransaction(() -> {
            Optional<TenantDetails> existing = datastoreHelper.findById(tenantId);
            if (existing.isEmpty()) {
                afterCommit(() -> invalidateCache(tenantId));
                return;
            }
            TenantDetails tenant = existing.get();
            if (tenant.status() != TenantStatus.DELETED) {
                throw new IllegalStateException("Tenant '" + tenantId
                        + "' must be in DELETED status before it can be removed (current status: "
                        + tenant.status() + ")");
            }
            if (TenantLifecycleAttributes.isTombstoned(tenant)) {
                throw new IllegalStateException("Tenant '" + tenantId
                        + "' is tombstoned by a completed termination and its record must be retained");
            }
            List<TenantDataPurger> participants = new ArrayList<>();
            List<String> skippedPurgers = new ArrayList<>();
            for (TenantDataPurger purger : purgers) {
                if (purger == null) {
                    continue;
                }
                // A registered bean is not a participant that can erase this tenant's data: a
                // purger that reports canPurge(tenantId) == false must not be counted (nor
                // invoked), or the delete would succeed while rows remain.
                if (purger.canPurge(tenantId)) {
                    participants.add(purger);
                } else {
                    skippedPurgers.add(purger.getClass().getName());
                    log.warn("TenantDataPurger '{}' reports canPurge(tenantId) == false for tenant "
                            + "'{}' — skipping it as an erasure non-participant",
                            purger.getClass().getName(), tenantId);
                }
            }
            if (deleteRequiresErasureParticipant && participants.isEmpty() && !canDropSchema()) {
                String message = "Tenant '" + tenantId + "' cannot be deleted: no "
                        + "TenantDataPurger bean is registered and no TenantSchemaCleanup bean that can "
                        + "drop a schema is available to erase its "
                        + "data, and holon.tenant.admin.delete-requires-erasure-participant is true "
                        + "(fail closed). Register a purge participant, use "
                        + "TenantOffboardingService.terminate(...) for a tracked offboarding with "
                        + "retention, or explicitly opt out by setting "
                        + "holon.tenant.admin.delete-requires-erasure-participant=false (unsafe: the "
                        + "tenant's data would be left behind with no signal).";
                if (!skippedPurgers.isEmpty()) {
                    message += " Skipped purger(s) that report canPurge(tenantId) == false for tenant '"
                            + tenantId + "': " + String.join(", ", skippedPurgers) + ".";
                }
                throw new IllegalStateException(message);
            }
            // Erase tenant-owned data before the registry row is removed, inside this transaction:
            // a participant failure propagates and rolls the delete back so the row survives and
            // the operator can retry, instead of leaving data behind with no signal.
            eraseTenantData(tenantId, participants);
            datastoreHelper.delete(tenantId);
            afterCommit(() -> {
                invalidateCache(tenantId);
                publishInvalidation(tenantId, "deleted");
                publishStatusChanged(tenantId, TenantStatus.DELETED, TenantStatus.DELETED);
            });
        });
    }

    @Override
    public TenantDetails suspend(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        authorizer.authorize("suspend");
        return inPlatformTransaction(() -> {
            TenantDetails existing = requireInternal(tenantId);
            refuseIfTombstoned(tenantId, existing);
            TenantDetails suspended = existing.toBuilder().status(TenantStatus.SUSPENDED).build();
            TenantDetails saved = datastoreHelper.save(suspended);
            afterCommit(() -> {
                invalidateCache(tenantId);
                publishInvalidation(tenantId, "suspended");
                if (existing.status() != TenantStatus.SUSPENDED) {
                    publishStatusChanged(tenantId, existing.status(), TenantStatus.SUSPENDED);
                }
            });
            return saved;
        });
    }

    @Override
    public TenantDetails activate(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        authorizer.authorize("activate");
        return inPlatformTransaction(() -> {
            TenantDetails existing = requireInternal(tenantId);
            refuseIfTombstoned(tenantId, existing);
            TenantDetails activated = existing.toBuilder().status(TenantStatus.ACTIVE).build();
            TenantDetails saved = datastoreHelper.save(activated);
            afterCommit(() -> {
                invalidateCache(tenantId);
                publishInvalidation(tenantId, "activated");
                if (existing.status() != TenantStatus.ACTIVE) {
                    publishStatusChanged(tenantId, existing.status(), TenantStatus.ACTIVE);
                }
            });
            return saved;
        });
    }

    @Override
    public long countAll() {
        authorizer.authorize("countAll");
        return TenantContext.callInPlatformScope(datastoreHelper::count);
    }

    @Override
    public long countByStatus(TenantStatus status) {
        Objects.requireNonNull(status, "status must not be null");
        authorizer.authorize("countByStatus");
        return TenantContext.callInPlatformScope(() -> datastoreHelper.countByStatus(status));
    }

    @Override
    public long countByPlan(TenantPlan plan) {
        Objects.requireNonNull(plan, "plan must not be null");
        authorizer.authorize("countByPlan");
        return TenantContext.callInPlatformScope(() -> datastoreHelper.countByPlan(plan));
    }

    @Override
    public List<TenantDetails> findSlice(int offset, int limit, String searchTerm) {
        validatePagination(offset, limit);
        authorizer.authorize("findSlice");
        return TenantContext.callInPlatformScope(() -> datastoreHelper.findSlice(offset, limit, searchTerm));
    }

    @Override
    public long count(String searchTerm) {
        authorizer.authorize("count");
        return TenantContext.callInPlatformScope(() -> datastoreHelper.count(searchTerm));
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private TenantDetails requireInternal(String tenantId) {
        return datastoreHelper.findById(tenantId)
                .orElseThrow(() -> new IllegalArgumentException("Tenant not found: " + tenantId));
    }

    private static void refuseIfTombstoned(String tenantId, TenantDetails existing) {
        if (TenantLifecycleAttributes.isTombstoned(existing)) {
            throw new IllegalStateException("Tenant '" + tenantId
                    + "' is tombstoned by a completed termination and cannot be reactivated or modified");
        }
    }

    /**
     * Publishes a cross-instance cache invalidation after commit. Failures are logged, not
     * propagated: the local cache has already been evicted and the TTL bounds staleness on other
     * instances if a broker is down.
     */
    private void publishInvalidation(String tenantId, String reason) {
        try {
            invalidationPublisher.publishInvalidation(tenantId, reason);
        } catch (RuntimeException e) {
            log.error("Failed to publish tenant cache invalidation for '{}' ({})", tenantId, reason, e);
        }
    }

    /**
     * Evicts {@code tenantId} from {@link CachingTenantDetailsLoader}'s cache, if the active
     * {@link TenantDetailsLoader} bean is one — so this write is visible on the very next request
     * instead of only after the cache TTL elapses.
     */
    private void invalidateCache(String tenantId) {
        tenantDetailsLoader.filter(CachingTenantDetailsLoader.class::isInstance)
                .map(CachingTenantDetailsLoader.class::cast)
                .ifPresent(cache -> cache.invalidate(tenantId));
    }

    private void publishStatusChanged(String tenantId, TenantStatus previous, TenantStatus next) {
        try {
            eventPublisher.publishEvent(new TenantStatusChangedEvent(this, tenantId, previous, next));
        } catch (RuntimeException e) {
            log.error("Failed to publish TenantStatusChangedEvent for tenant '{}' ({} -> {})",
                    tenantId, previous, next, e);
        }
    }

    /**
     * Whether a registered schema cleanup can actually erase a tenant's schema. A bean that is
     * wired without its delegate reports {@code false}, and must not be mistaken for an erasure
     * participant — otherwise the fail-closed check would pass while nothing can be erased.
     */
    private boolean canDropSchema() {
        return schemaCleanup != null && schemaCleanup.canDropSchema();
    }

    /**
     * Invokes every erasure participant before the tenant row is removed. Runs inside
     * {@link #delete(String)}'s platform-scope transaction; failures propagate so the transaction
     * rolls back and the registry row survives for a retry.
     */
    private void eraseTenantData(String tenantId, List<TenantDataPurger> participants) {
        // Re-enter platform scope so purgers and schema cleanup share the same explicit guarantee
        // even if this helper is ever called from another path.
        TenantContext.runInPlatformScope(() -> {
            for (TenantDataPurger purger : participants) {
                purger.purge(tenantId);
            }
            if (schemaCleanup != null) {
                if (canDropSchema()) {
                    schemaCleanup.dropSchema(tenantId);
                } else {
                    log.warn("TenantSchemaCleanup '{}' reports that it cannot drop a schema — "
                            + "schema for tenant '{}' was NOT dropped during deletion",
                            schemaCleanup.getClass().getName(), tenantId);
                }
                schemaCleanup.evictTenantPool(tenantId);
            }
        });
    }

    /**
     * Runs {@code action} in platform scope, in a transaction that begins <em>after</em> the scope
     * is active — see the class Javadoc for why an {@code @Transactional} annotation is not
     * enough here. Without a transaction manager the action simply runs in platform scope.
     */
    private <T> T inPlatformTransaction(Supplier<T> action) {
        return TenantContext.callInPlatformScope(() -> transactionTemplate != null
                ? transactionTemplate.execute(status -> action.get())
                : action.get());
    }

    private void inPlatformTransaction(Runnable action) {
        inPlatformTransaction(() -> {
            action.run();
            return null;
        });
    }

    /**
     * Runs the action after the surrounding transaction commits, or immediately when no
     * transaction synchronization is active (unit tests / non-transactional callers).
     */
    private static void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    private static void validatePagination(int offset, int limit) {
        if (offset < 0) {
            throw new IllegalArgumentException("offset must not be negative");
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be greater than zero");
        }
    }
}

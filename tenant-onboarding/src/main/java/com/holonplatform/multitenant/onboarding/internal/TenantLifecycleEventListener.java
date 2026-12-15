package com.holonplatform.multitenant.onboarding.internal;

import com.holonplatform.multitenant.CachingTenantDetailsLoader;
import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.event.TenantPlanChangedEvent;
import com.holonplatform.multitenant.event.TenantStatusChangedEvent;
import com.holonplatform.multitenant.onboarding.TenantRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Objects;

/**
 * Keeps the platform tenant record and the tenant-details cache in step with lifecycle events
 * published by other modules.
 *
 * <h2>Why the plan has to be copied here</h2>
 * <p>Plan and feature checks read {@link TenantDetails#plan()}, not the billing subscription.
 * When billing changes a subscription's plan it publishes {@link TenantPlanChangedEvent} and has
 * no way to write the tenant record itself (it does not own it). Without this listener a paid
 * upgrade would leave the tenant on its old plan — features and quotas would keep applying the
 * old entitlements, silently, until something else happened to rewrite the record.</p>
 *
 * <h2>Why caches are evicted here too</h2>
 * <p>The module that publishes a status or plan change already evicts its own cache, but eviction
 * is per instance and per bean. Evicting again here keeps the behaviour correct when the tenant
 * record is updated by a path that did not evict — and costs one map removal.</p>
 */
public class TenantLifecycleEventListener {

    private static final Logger log = LoggerFactory.getLogger(TenantLifecycleEventListener.class);

    private final TenantRepository tenantRepository;
    private final ObjectProvider<TenantDetailsLoader> loaderProvider;
    /** {@code null} when no transaction manager was supplied (unit tests). */
    private final TransactionTemplate transactionTemplate;

    public TenantLifecycleEventListener(TenantRepository tenantRepository,
            ObjectProvider<TenantDetailsLoader> loaderProvider) {
        this(tenantRepository, loaderProvider, null);
    }

    /**
     * @param transactionManager used to run the tenant-record update in a <em>new</em> transaction;
     *                           {@code null} runs it unwrapped
     */
    public TenantLifecycleEventListener(TenantRepository tenantRepository,
            ObjectProvider<TenantDetailsLoader> loaderProvider,
            PlatformTransactionManager transactionManager) {
        this.tenantRepository = Objects.requireNonNull(tenantRepository, "tenantRepository must not be null");
        this.loaderProvider = Objects.requireNonNull(loaderProvider, "loaderProvider must not be null");
        if (transactionManager != null) {
            this.transactionTemplate = new TransactionTemplate(transactionManager);
            // REQUIRES_NEW is essential: see onPlanChanged.
            this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        } else {
            this.transactionTemplate = null;
        }
    }

    /**
     * Applies a billing-side plan change to the platform tenant record.
     *
     * <h2>Why a new transaction, inside platform scope</h2>
     * <p>Billing publishes this event from its own {@code afterCommit} callback, so the publishing
     * transaction's EntityManager — and the JDBC connection it already holds, pinned to the
     * <em>tenant's</em> schema — is still bound to the thread. A plain repository call here joins
     * that context and runs {@code SELECT ... FROM tenant} against the tenant schema, which fails
     * with {@code Table "TENANT" not found}. Platform scope alone is not enough, because the
     * connection was acquired before it. Starting a new transaction (REQUIRES_NEW) suspends the
     * publisher's resources and acquires a fresh connection — and because the scope is already
     * active when that transaction begins, the fresh connection is the platform one.
     */
    @EventListener
    public void onPlanChanged(TenantPlanChangedEvent event) {
        String tenantId = event.getTenantId();
        try {
            // The tenant registry lives in the platform schema, so this read/write must not be
            // routed to whatever tenant happens to be bound on the publishing thread.
            TenantContext.runInPlatformScope(() -> {
                if (transactionTemplate != null) {
                    transactionTemplate.executeWithoutResult(status -> applyPlan(tenantId, event.getNewPlan()));
                } else {
                    applyPlan(tenantId, event.getNewPlan());
                }
            });
        } catch (RuntimeException e) {
            // The subscription change has already been committed; failing here must not break the
            // publisher, but it must be loud because entitlements are now out of sync.
            log.error("Failed to apply plan change to tenant '{}' (new plan {}). Feature and quota "
                    + "checks will keep using the previous plan until this is corrected.",
                    tenantId, event.getNewPlan(), e);
        } finally {
            invalidate(tenantId);
        }
    }

    private void applyPlan(String tenantId, TenantPlan newPlan) {
        tenantRepository.findById(tenantId).ifPresent(existing -> {
            if (existing.plan() == newPlan) {
                return;
            }
            tenantRepository.save(existing.toBuilder().plan(newPlan).build());
            log.info("Tenant '{}' plan updated to {} following a subscription plan change",
                    tenantId, newPlan);
        });
    }

    /** Drops cached tenant details so a status change takes effect on the next request. */
    @EventListener
    public void onStatusChanged(TenantStatusChangedEvent event) {
        invalidate(event.getTenantId());
    }

    private void invalidate(String tenantId) {
        TenantDetailsLoader loader = loaderProvider.getIfAvailable();
        if (loader instanceof CachingTenantDetailsLoader caching) {
            caching.invalidate(tenantId);
        }
    }
}

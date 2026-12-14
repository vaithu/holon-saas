package com.holonplatform.multitenant.mail.internal;

import com.holonplatform.mail.processor.MailProcessingReport;
import com.holonplatform.mail.processor.MailProcessor;
import com.holonplatform.mail.provider.MailProvider;
import com.holonplatform.mail.store.ProcessedMessageStore;
import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.mail.TenantMailAccount;
import com.holonplatform.multitenant.mail.TenantMailAccountResolver;
import com.holonplatform.multitenant.mail.TenantMailLock;
import com.holonplatform.multitenant.mail.TenantMailProcessorCustomizer;
import com.holonplatform.multitenant.mail.TenantMailProviderFactory;
import com.holonplatform.multitenant.mail.TenantMailSelector;
import com.holonplatform.multitenant.mail.TenantMailService;
import com.holonplatform.multitenant.mail.config.TenantMailProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Default {@link TenantMailService}: resolves, caches and runs one {@link MailProcessor} per
 * tenant, each inside that tenant's context.
 *
 * <p>The cache is a bounded LRU map guarded by an intrinsic lock. The lock is held only while
 * building or looking up an entry, never while polling a mailbox — polling is slow network work and
 * holding the lock across it would serialise every tenant behind the slowest mail server.
 */
public class DefaultTenantMailService implements TenantMailService {

    private static final Logger LOGGER = LoggerFactory.getLogger(DefaultTenantMailService.class);

    private final TenantMailSelector selector;
    private final TenantMailAccountResolver accountResolver;
    private final TenantMailProviderFactory providerFactory;
    private final List<TenantMailProcessorCustomizer> customizers;
    private final ProcessedMessageStore store;
    private final TenantMailLock lock;
    private final TenantMailProperties properties;

    private final Map<String, CachedProcessor> cache;

    /**
     * @param selector        selects the tenants to poll (not null)
     * @param accountResolver resolves each tenant's mailbox (not null)
     * @param providerFactory builds the provider for a mailbox (not null)
     * @param customizers     applied to every processor built, in order (not null, may be empty)
     * @param store           the processed-message store, or {@code null} to run without one
     * @param lock            guards each tenant's mailbox across nodes, or {@code null} for
     *                        {@link TenantMailLock#none()}
     * @param properties      the module configuration (not null)
     */
    public DefaultTenantMailService(TenantMailSelector selector,
                                    TenantMailAccountResolver accountResolver,
                                    TenantMailProviderFactory providerFactory,
                                    List<TenantMailProcessorCustomizer> customizers,
                                    ProcessedMessageStore store,
                                    TenantMailLock lock,
                                    TenantMailProperties properties) {
        this.selector = Objects.requireNonNull(selector, "selector must not be null");
        this.accountResolver = Objects.requireNonNull(accountResolver, "accountResolver must not be null");
        this.providerFactory = Objects.requireNonNull(providerFactory, "providerFactory must not be null");
        this.customizers = List.copyOf(Objects.requireNonNull(customizers, "customizers must not be null"));
        this.store = store;
        this.lock = lock == null ? TenantMailLock.none() : lock;
        this.properties = Objects.requireNonNull(properties, "properties must not be null");

        final int capacity = Math.max(1, properties.getProcessorCacheSize());
        this.cache = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CachedProcessor> eldest) {
                if (size() <= capacity) {
                    return false;
                }
                LOGGER.debug("Mail processor cache is full ({}), evicting least recently used tenant '{}'",
                        capacity, eldest.getKey());
                closeQuietly(eldest.getValue());
                return true;
            }
        };
    }

    @Override
    public Optional<MailProcessingReport> poll(TenantDetails tenant) {
        Objects.requireNonNull(tenant, "tenant must not be null");

        // The lease is taken before the tenant is bound, and released after it is unbound, so the
        // lock table is always read and written through the platform connection. It coordinates
        // across tenants, so it cannot live in a tenant schema.
        final Optional<TenantMailLock.Lease> lease = acquireOnPlatform(tenant.tenantId());
        if (lease.isEmpty()) {
            LOGGER.debug("Mailbox of tenant '{}' is already being polled elsewhere, skipping this cycle",
                    tenant.tenantId());
            return Optional.empty();
        }
        try {
            // Everything below runs with the tenant bound: the account resolver may read tenant
            // settings, the customizers may read tenant data, and the store writes the activity log
            // into the tenant schema.
            return TenantContextTemplate.call(tenant, () -> pollInContext(tenant));
        } finally {
            releaseOnPlatform(lease.get());
        }
    }

    /**
     * Acquires the lease with the tenant context temporarily unbound.
     *
     * <p>{@link #poll(TenantDetails)} may be called from a thread that already has a tenant bound —
     * an admin screen triggering a manual poll is the obvious case — and the lease must not be
     * written into whichever schema that thread happened to be using.
     */
    private Optional<TenantMailLock.Lease> acquireOnPlatform(String tenantId) {
        final TenantDetails bound = TenantContext.get().orElse(null);
        if (bound != null) {
            TenantContext.clear();
        }
        try {
            return lock.tryAcquire(tenantId, properties.getLock().getLeaseDuration());
        } finally {
            if (bound != null) {
                TenantContext.set(bound);
            }
        }
    }

    /** Releases the lease against the platform schema, for the same reason as acquisition. */
    private void releaseOnPlatform(TenantMailLock.Lease lease) {
        final TenantDetails bound = TenantContext.get().orElse(null);
        if (bound != null) {
            TenantContext.clear();
        }
        try {
            lease.close();
        } catch (RuntimeException e) {
            // Releasing is best-effort: the lease expires on its own, and a failure here must not
            // mask whatever the poll itself returned or threw.
            LOGGER.debug("Failed to release the mailbox lease of tenant '{}': {}",
                    lease.tenantId(), e.getMessage());
        } finally {
            if (bound != null) {
                TenantContext.set(bound);
            }
        }
    }

    private Optional<MailProcessingReport> pollInContext(TenantDetails tenant) {
        final Optional<TenantMailAccount> account = accountResolver.resolve(tenant);
        if (account.isEmpty()) {
            LOGGER.trace("Tenant '{}' has no mailbox configured, skipping", tenant.tenantId());
            return Optional.empty();
        }
        final MailProcessor processor = processorFor(tenant, account.get());
        try {
            final MailProcessingReport report = processor.process();
            LOGGER.debug("Tenant '{}' mailbox '{}': fetched {}, handled {}, skipped {}, failed {} in {}",
                    tenant.tenantId(), account.get().accountId(), report.fetched(), report.handled(),
                    report.skipped(), report.failed(), report.duration());
            return Optional.of(report);
        } catch (RuntimeException e) {
            // A failure here is usually a stale or revoked credential. Dropping the cached
            // processor means the next cycle rebuilds it rather than retrying a dead client.
            if (properties.isEvictOnFailure()) {
                evict(tenant.tenantId());
            }
            throw e;
        }
    }

    @Override
    public List<MailProcessingReport> pollAll() {
        // Selection runs outside any tenant context: the tenant registry lives in the platform
        // schema.
        List<TenantDetails> tenants = selector.selectTenants();
        if (tenants == null || tenants.isEmpty()) {
            return List.of();
        }
        final int max = properties.getMaxTenantsPerCycle();
        if (max > 0 && tenants.size() > max) {
            LOGGER.debug("Limiting this cycle to {} of {} tenants", max, tenants.size());
            tenants = tenants.subList(0, max);
        }

        final List<MailProcessingReport> reports = new ArrayList<>(tenants.size());
        for (TenantDetails tenant : tenants) {
            try {
                poll(tenant).ifPresent(reports::add);
            } catch (RuntimeException e) {
                // Isolated on purpose: one tenant with an unreachable mailbox must not stop the
                // rest of the deployment from being polled.
                LOGGER.error("Mailbox polling failed for tenant '{}': {}", tenant.tenantId(), e.getMessage(), e);
            }
        }
        return List.copyOf(reports);
    }

    @Override
    public void evict(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        final CachedProcessor removed;
        synchronized (cache) {
            removed = cache.remove(tenantId);
        }
        if (removed != null) {
            LOGGER.debug("Evicted cached mail processor of tenant '{}'", tenantId);
            closeQuietly(removed);
        }
    }

    @Override
    public void evictAll() {
        final List<CachedProcessor> removed;
        synchronized (cache) {
            removed = List.copyOf(cache.values());
            cache.clear();
        }
        removed.forEach(DefaultTenantMailService::closeQuietly);
    }

    /**
     * Returns the cached processor of a tenant, rebuilding it when absent or when the tenant's
     * mailbox configuration has changed since it was built.
     */
    private MailProcessor processorFor(TenantDetails tenant, TenantMailAccount account) {
        final String tenantId = tenant.tenantId();
        CachedProcessor stale = null;
        try {
            synchronized (cache) {
                final CachedProcessor cached = cache.get(tenantId);
                if (cached != null) {
                    if (cached.account().equals(account)) {
                        return cached.processor();
                    }
                    // Configuration changed: rebuild rather than keep serving the old mailbox.
                    LOGGER.debug("Mailbox configuration of tenant '{}' changed, rebuilding processor", tenantId);
                    cache.remove(tenantId);
                    stale = cached;
                }
                final CachedProcessor created = build(tenant, account);
                cache.put(tenantId, created);
                return created.processor();
            }
        } finally {
            closeQuietly(stale);
        }
    }

    private CachedProcessor build(TenantDetails tenant, TenantMailAccount account) {
        final MailProvider provider = providerFactory.create(tenant, account);
        if (provider == null) {
            throw new IllegalStateException(
                    "TenantMailProviderFactory returned null for tenant '" + tenant.tenantId() + "'");
        }
        final MailProcessor.Builder builder = MailProcessor.builder(provider);
        if (store != null) {
            builder.store(store);
        }
        for (TenantMailProcessorCustomizer customizer : customizers) {
            customizer.customize(tenant, account, builder);
        }
        LOGGER.info("Built mail processor for tenant '{}' on mailbox '{}'", tenant.tenantId(), account.accountId());
        return new CachedProcessor(account, provider, builder.build());
    }

    private static void closeQuietly(CachedProcessor cached) {
        if (cached == null || !(cached.provider() instanceof AutoCloseable closeable)) {
            return;
        }
        try {
            closeable.close();
        } catch (Exception e) {
            LOGGER.warn("Failed to close mail provider of mailbox '{}': {}",
                    cached.account().accountId(), e.getMessage());
        }
    }

    /** A built processor together with the configuration it was built from. */
    private record CachedProcessor(TenantMailAccount account, MailProvider provider, MailProcessor processor) {
    }
}

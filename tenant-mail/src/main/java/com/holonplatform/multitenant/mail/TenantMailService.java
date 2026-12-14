package com.holonplatform.multitenant.mail;

import com.holonplatform.mail.processor.MailProcessingReport;
import com.holonplatform.multitenant.TenantDetails;

import java.util.List;
import java.util.Optional;

/**
 * Runs mailbox automation for the tenants of a SaaS deployment.
 *
 * <p>Every method guarantees the same thing: the work for a tenant runs with that tenant's context
 * bound, so the activity log and any business writes performed by handlers land in that tenant's
 * schema. This matters more than it may appear — the tenant-aware data source silently falls back
 * to the platform schema when no context is bound, so a background job that forgets to bind does
 * not fail loudly, it quietly corrupts the platform database.
 *
 * <p>Obtain an instance as a Spring bean; it is created by the module auto-configuration.
 */
public interface TenantMailService {

    /**
     * Polls the mailbox of a single tenant.
     *
     * <p>Returns empty when the tenant has no mailbox configured, which is the normal state for
     * tenants that have not enabled the feature.
     *
     * @param tenant the tenant to poll (not null)
     * @return the processing report, or empty when the tenant has no mailbox
     * @throws RuntimeException if polling fails; callers that iterate tenants should isolate this
     */
    Optional<MailProcessingReport> poll(TenantDetails tenant);

    /**
     * Polls every tenant returned by the configured {@link TenantMailSelector}.
     *
     * <p>Failures are isolated per tenant: one unreachable mailbox or one expired credential does
     * not stop the remaining tenants from being polled. Tenants that fail are logged and omitted
     * from the result.
     *
     * @return the reports of the tenants that were polled, never {@code null}
     */
    List<MailProcessingReport> pollAll();

    /**
     * Discards the cached processor and provider of a tenant.
     *
     * <p>Call this when a tenant's mailbox configuration changes, or when a tenant is suspended or
     * deleted, so the next poll rebuilds from current configuration and any held connection is
     * released. Evicting an unknown tenant is a no-op.
     *
     * @param tenantId the tenant identifier (not null)
     */
    void evict(String tenantId);

    /**
     * Discards all cached processors and providers.
     */
    void evictAll();
}

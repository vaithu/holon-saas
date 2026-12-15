package com.holonplatform.multitenant.onboarding;

import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Orchestrates the complete lifecycle of bringing a new tenant into service:
 * create tenant record → provision database schema → run Flyway → activate.
 *
 * <h2>Guaranteed lifecycle</h2>
 * <ol>
 *   <li>Validate the {@link TenantOnboardingRequest}.</li>
 *   <li>Check for duplicate tenant ID — throws {@link com.holonplatform.multitenant.onboarding.exception.TenantAlreadyExistsException} if found.</li>
 *   <li>Persist the tenant with status {@code PROVISIONING}.</li>
 *   <li>Create the database schema (if using {@code SCHEMA_PER_TENANT} strategy).</li>
 *   <li>Execute all Flyway migration scripts at {@code classpath:db/tenant-migration}.</li>
 *   <li>Update tenant status to {@code ACTIVE}.</li>
 *   <li>Publish {@link com.holonplatform.multitenant.onboarding.event.TenantOnboardingCompletedEvent}.</li>
 * </ol>
 *
 * <h2>Failure handling</h2>
 * <p>If any step after persistence fails, the tenant is marked {@code DELETED} in the
 * repository and a {@link com.holonplatform.multitenant.onboarding.event.TenantOnboardingFailedEvent}
 * is published before re-throwing the wrapped exception.
 *
 * <h2>Shared-schema mode</h2>
 * <p>When no {@code TenantSchemaInitializer} bean is present (e.g. {@code SHARED} strategy)
 * the schema provisioning step is skipped automatically.
 *
 * <h2>Minimal usage</h2>
 * <pre>{@code
 * TenantOnboardingResult result = onboardingService.onboard(
 *     TenantOnboardingRequest.builder("acme")
 *         .name("Acme Corporation")
 *         .plan(TenantPlan.PROFESSIONAL)
 *         .adminEmail("admin@acme.com")
 *         .locale("en-US")
 *         .timezone("America/New_York")
 *         .build());
 *
 * result.orThrow(); // throws if onboarding failed
 * TenantDetails activeTenant = result.tenant();
 * }</pre>
 */
public interface TenantOnboardingService {

    /**
     * Tenant attribute recording when a {@code PROVISIONING} row was written (epoch millis).
     * Used by {@link #cleanupStaleProvisioning(java.time.Duration)} to age out abandoned
     * provisioning attempts.
     */
    String PROVISIONING_STARTED_AT_ATTRIBUTE = "_provisioningStartedAt";

    /**
     * Onboards a new tenant synchronously.
     *
     * <p>The call blocks until schema provisioning and all Flyway migrations complete.
     * For large migration sets consider running this on a background thread.
     *
     * @param request the onboarding request; must not be null
     * @return a {@link TenantOnboardingResult} describing the outcome
     * @throws com.holonplatform.multitenant.onboarding.exception.TenantAlreadyExistsException
     *         if a tenant with the same ID is already registered
     * @throws com.holonplatform.multitenant.onboarding.exception.TenantOnboardingException
     *         if schema creation or Flyway migration fails
     */
    TenantOnboardingResult onboard(TenantOnboardingRequest request);

    /**
     * Returns {@code true} if the tenant with the given ID has already been onboarded
     * (i.e. exists in the {@link TenantRepository}).
     *
     * @param tenantId the tenant ID to check; must not be null
     */
    boolean isOnboarded(String tenantId);

    /**
     * Resumes a tenant left in {@code PROVISIONING} by an earlier interrupted onboarding run:
     * re-runs schema migration and activates the tenant. If the tenant is already
     * {@code ACTIVE}, returns it unchanged.
     *
     * @param tenantId the tenant ID to resume; must not be null
     * @return a successful result once the tenant is ACTIVE
     * @throws com.holonplatform.multitenant.onboarding.exception.TenantOnboardingException
     *         if the tenant does not exist, is not resumable, or provisioning fails
     */
    default TenantOnboardingResult resumeProvisioning(String tenantId) {
        throw new UnsupportedOperationException(
                "resumeProvisioning is not implemented by " + getClass().getName());
    }

    /**
     * Removes tenants that have been stuck in {@code PROVISIONING} for longer than
     * {@code maxAge}, dropping their schema (best effort) and freeing their identifier.
     * Tenants whose provisioning timestamp is unknown are skipped and logged at WARN.
     *
     * @param maxAge minimum age of a {@code PROVISIONING} row before it is considered stale;
     *               must not be null or negative
     * @return the number of stale tenants cleaned up
     */
    default int cleanupStaleProvisioning(java.time.Duration maxAge) {
        throw new UnsupportedOperationException(
                "cleanupStaleProvisioning is not implemented by " + getClass().getName());
    }

    /**
     * Variant of {@link #cleanupStaleProvisioning(java.time.Duration)} that stops before each
     * tenant when {@code lockHeld} reports the caller's job-lock lease has been lost.
     *
     * <p>Used by the scheduled reaper so a run that outlives its {@code JobLock} lease does not
     * keep deleting schemas while another instance may already have taken over the job.
     *
     * @param maxAge   minimum age of a {@code PROVISIONING} row before it is considered stale
     * @param lockHeld returns {@code false} once the lock lease is no longer believed held; may be
     *                 {@code null} to mean "always held"
     * @return the number of stale tenants cleaned up before stopping
     */
    default int cleanupStaleProvisioning(java.time.Duration maxAge, BooleanSupplier lockHeld) {
        return cleanupStaleProvisioning(maxAge);
    }

    /**
     * Returns the recorded provisioning history for the tenant, oldest first. Returns an empty
     * list when the tenant does not exist or no history was recorded (for example an existing
     * tenant created before history recording was introduced).
     *
     * @param tenantId the tenant ID; must not be null
     */
    default List<ProvisioningHistoryEntry> provisioningHistory(String tenantId) {
        return List.of();
    }
}


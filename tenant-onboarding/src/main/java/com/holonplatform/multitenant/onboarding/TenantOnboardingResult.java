package com.holonplatform.multitenant.onboarding;

import com.holonplatform.multitenant.TenantDetails;

import java.util.List;
import java.util.Objects;

/**
 * The result of a tenant onboarding operation.
 *
 * <p>Always produced by {@link TenantOnboardingService#onboard(TenantOnboardingRequest)}.
 * On success ({@link #success()} == {@code true}) the provisioned {@link TenantDetails}
 * is available via {@link #tenant()}. On failure the cause is accessible via
 * {@link #cause()} and a human-readable summary via {@link #errorMessage()}.
 *
 * <p>Listener failures while publishing the onboarding-completed event are never silently
 * swallowed: they are logged at ERROR and carried on the successful result via
 * {@link #listenerFailures()} so callers can surface or retry them.
 *
 * @param success           {@code true} if the tenant was onboarded and its schema migrated
 * @param tenantId          the requested tenant ID (always set, even on failure)
 * @param tenant            the provisioned {@link TenantDetails}; non-null on success, null on failure
 * @param errorMessage      human-readable failure description (null on success)
 * @param cause             the root exception (null on success)
 * @param listenerFailures  exceptions thrown by event listeners while publishing the
 *                          completion event; empty when none failed
 */
public record TenantOnboardingResult(
        boolean success,
        String tenantId,
        TenantDetails tenant,
        String errorMessage,
        Throwable cause,
        List<Throwable> listenerFailures
) {

    public TenantOnboardingResult {
        listenerFailures = listenerFailures == null ? List.of() : List.copyOf(listenerFailures);
    }

    /**
     * Source-compatible constructor for callers that predate the listener-failure field.
     */
    public TenantOnboardingResult(boolean success,
                                  String tenantId,
                                  TenantDetails tenant,
                                  String errorMessage,
                                  Throwable cause) {
        this(success, tenantId, tenant, errorMessage, cause, List.of());
    }

    // -------------------------------------------------------------------------
    // Factories
    // -------------------------------------------------------------------------

    /**
     * Creates a successful result.
     *
     * @param tenant the fully provisioned and activated {@link TenantDetails}; must not be null
     */
    public static TenantOnboardingResult success(TenantDetails tenant) {
        return success(tenant, List.of());
    }

    /**
     * Creates a successful result carrying any listener failures encountered while publishing
     * the onboarding-completed event.
     *
     * @param tenant           the fully provisioned and activated {@link TenantDetails}; must not be null
     * @param listenerFailures failures thrown by listeners; may be null or empty
     */
    public static TenantOnboardingResult success(TenantDetails tenant, List<Throwable> listenerFailures) {
        Objects.requireNonNull(tenant, "tenant must not be null");
        return new TenantOnboardingResult(true, tenant.tenantId(), tenant, null, null, listenerFailures);
    }

    /**
     * Creates a failed result.
     *
     * @param tenantId     the tenant ID that failed
     * @param errorMessage human-readable description of the failure
     * @param cause        the root exception
     */
    public static TenantOnboardingResult failure(String tenantId, String errorMessage, Throwable cause) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return new TenantOnboardingResult(false, tenantId, null, errorMessage, cause, List.of());
    }

    // -------------------------------------------------------------------------
    // Convenience
    // -------------------------------------------------------------------------

    /** Returns {@code true} if at least one onboarding listener failed after activation. */
    public boolean hasListenerFailures() {
        return !listenerFailures.isEmpty();
    }

    /** Throws if this result is a failure; returns {@code this} otherwise (for chaining). */
    public TenantOnboardingResult orThrow() {
        if (!success) {
            throw new RuntimeException("Tenant onboarding failed for '" + tenantId + "': " + errorMessage, cause);
        }
        return this;
    }
}

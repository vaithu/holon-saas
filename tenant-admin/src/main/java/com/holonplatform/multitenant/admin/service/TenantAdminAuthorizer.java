package com.holonplatform.multitenant.admin.service;

/**
 * Authorization SPI for platform-level tenant administration.
 *
 * <p>{@link TenantAdminService} is a platform API: it reads and mutates the control-plane
 * {@code tenant} registry rather than a tenant's own schema. Every public method on the service
 * invokes {@link #authorize(String)} before touching the datastore, so a misconfigured or absent
 * security layer fails closed instead of exposing tenant CRUD to any bean caller.</p>
 *
 * <p>The default implementation registered by
 * {@link com.holonplatform.multitenant.admin.TenantAdminAutoConfiguration} is a Spring Security
 * check ({@code SpringSecurityTenantAdminAuthorizer}) requiring the authority configured by
 * {@code holon.tenant.admin.required-role} (default {@code PLATFORM_ADMIN}). Applications may
 * replace it with a custom bean of this type (for example an API-key or service-account
 * authorizer) — the auto-configuration backs off when one is present.</p>
 */
@FunctionalInterface
public interface TenantAdminAuthorizer {

    /**
     * Authorizes the named tenant-administration operation for the current caller.
     *
     * <p>Implementations must fail closed: throw an unchecked exception when no authenticated
     * principal is bound or the required authority is absent. Returning normally grants access.</p>
     *
     * @param operation logical operation name, e.g. {@code "findAll"} or {@code "suspend"}
     * @throws RuntimeException when the caller is not authorized to perform the operation
     */
    void authorize(String operation);
}

package com.holonplatform.multitenant.audit;

/**
 * SPI for resolving the client IP address recorded on an audit entry.
 *
 * <p>{@code AuditAspect} calls this for every entry it writes and stores the result through
 * {@link AuditEntry.Builder#ipAddress(String)}. Returning {@code null} or a blank string simply
 * leaves {@link AuditEntry#getIpAddress()} empty — the normal case for background jobs, scheduled
 * tasks and message listeners, where no HTTP request exists.
 *
 * <p>The default implementation registered by {@code TenantAuditAutoConfiguration}
 * ({@code HttpRequestIpAddressResolver}) reads the address of the current servlet request when
 * Spring Web is on the classpath. Register your own bean to source the address from something
 * else (an API gateway header, a gRPC peer, ...).
 */
@FunctionalInterface
public interface IpAddressResolver {

    /** Resolver that never resolves an address. */
    IpAddressResolver NONE = () -> null;

    /**
     * Returns the originating client IP address for the current execution context.
     *
     * @return the client IP address, or {@code null} when unavailable
     */
    String resolveIpAddress();
}

package com.holonplatform.multitenant.security.session;

/**
 * Reaction when {@link TenantSessionValidationFilter} observes an authenticated session whose
 * principal changed (a login or identity switch within an existing session).
 *
 * <p>Spring Security already rotates the session id on standard form login (its
 * {@code sessionManagement().sessionFixation(...)} default is {@code changeSessionId}); this
 * policy covers the case where a session carrying one principal is reused for another, which is
 * exactly the fixation pattern an attacker tries after planting a pre-login session id.
 */
public enum TenantSessionFixationPolicy {

    /**
     * Rotate the container session id via {@code HttpServletRequest#changeSessionId()} (Servlet
     * 3.1+), preserving the session's attributes and security context. Default and recommended.
     */
    CHANGE_SESSION_ID,

    /**
     * Invalidate the session, clear the security context and refuse the request with
     * {@code 401} so the client must authenticate again. The safest option, at the cost of
     * forcing a re-login.
     */
    INVALIDATE_SESSION,

    /**
     * Do not rotate or invalidate: revoke the old registry record and register the new principal
     * under the same container session id. Intended for applications that manage fixation
     * protection entirely in their own Spring Security configuration.
     */
    NONE
}

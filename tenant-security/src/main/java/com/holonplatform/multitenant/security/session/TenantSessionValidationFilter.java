package com.holonplatform.multitenant.security.session;

import com.holonplatform.multitenant.security.TenantAwareUserDetails;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Servlet filter that registers authenticated sessions, enforces the
 * {@link TenantSessionRegistry}'s revocation and idle-timeout state, and applies the configured
 * {@link TenantSessionFixationPolicy} when a session's principal changes.
 *
 * <h2>Fail-closed behaviour</h2>
 * <p>Requests without an authenticated {@link TenantAwareUserDetails} principal, or without an
 * HTTP session (stateless bearer/API-key authentication), pass through untouched. For an
 * authenticated session-backed request:
 * <ul>
 *   <li>the first sighting of an authenticated session registers it in the registry (the
 *       concurrency limit may revoke that user's oldest sessions);</li>
 *   <li>subsequent sightings require {@link TenantSessionRegistry#isActive(String)} to be
 *       {@code true} — a revoked, idle-expired or absolutely expired session is invalidated, the
 *       security context is cleared and the request is rejected with {@code 401};</li>
 *   <li>a session whose stored principal differs from the currently authenticated principal is
 *       treated as an identity switch: the old registry record is revoked and the fixation policy
 *       is applied.</li>
 * </ul>
 *
 * <h2>Activity tracking</h2>
 * <p>Last-accessed timestamps are written at most once per configured touch interval (default
 * 60s), so a busy session does not cause a database write on every request. A zero or negative
 * interval touches on every request.
 *
 * <h2>Filter ordering</h2>
 * <p>Runs after Spring Security's filter chain ({@code -100}) and before the principal-based
 * tenant binding filter ({@code -60}); the default order is {@code -70}.
 */
public class TenantSessionValidationFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(TenantSessionValidationFilter.class);

    /** Session attribute storing the principal name the session was registered for. */
    public static final String SESSION_PRINCIPAL_ATTRIBUTE = "holon.tenant.session.principal";

    /** Session attribute storing the epoch-millis timestamp of the last registry touch. */
    public static final String SESSION_TOUCH_ATTRIBUTE = "holon.tenant.session.lastTouch";

    /** Default minimum interval between last-accessed writes. */
    public static final Duration DEFAULT_TOUCH_INTERVAL = Duration.ofSeconds(60);

    private final TenantSessionRegistry registry;
    private final TenantSessionFixationPolicy fixationPolicy;
    private final Duration touchInterval;
    private final Clock clock;

    public TenantSessionValidationFilter(TenantSessionRegistry registry,
                                         TenantSessionFixationPolicy fixationPolicy,
                                         Duration touchInterval) {
        this(registry, fixationPolicy, touchInterval, Clock.systemUTC());
    }

    public TenantSessionValidationFilter(TenantSessionRegistry registry,
                                         TenantSessionFixationPolicy fixationPolicy,
                                         Duration touchInterval, Clock clock) {
        this.registry = Objects.requireNonNull(registry, "registry must not be null");
        this.fixationPolicy = fixationPolicy != null
                ? fixationPolicy : TenantSessionFixationPolicy.CHANGE_SESSION_ID;
        this.touchInterval = touchInterval != null ? touchInterval : DEFAULT_TOUCH_INTERVAL;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            filterChain.doFilter(request, response);
            return;
        }
        if (!(authentication.getPrincipal() instanceof TenantAwareUserDetails tenantUser)) {
            filterChain.doFilter(request, response);
            return;
        }

        HttpSession session = request.getSession(false);
        if (session == null) {
            // Stateless authentication (JWT, API key) has no server session to track or revoke.
            filterChain.doFilter(request, response);
            return;
        }

        String sessionId = session.getId();
        String username = authentication.getName();
        Instant now = clock.instant();
        Object storedPrincipal = session.getAttribute(SESSION_PRINCIPAL_ATTRIBUTE);

        if (storedPrincipal == null) {
            try {
                registry.register(buildSession(sessionId, tenantUser, username, request, now));
            } catch (RuntimeException e) {
                log.error("Could not register session for user '{}' in tenant '{}' — refusing request",
                        username, tenantUser.getTenantId(), e);
                rejectSession(session, response, "Session could not be verified");
                return;
            }
            session.setAttribute(SESSION_PRINCIPAL_ATTRIBUTE, username);
            session.setAttribute(SESSION_TOUCH_ATTRIBUTE, now.toEpochMilli());
            filterChain.doFilter(request, response);
            return;
        }

        if (!username.equals(storedPrincipal)) {
            if (!handleIdentitySwitch(request, session, tenantUser, username, sessionId, now, response)) {
                return;
            }
            filterChain.doFilter(request, response);
            return;
        }

        boolean active;
        try {
            active = registry.isActive(sessionId);
        } catch (RuntimeException e) {
            log.error("Could not verify session state for user '{}' — refusing request", username, e);
            rejectSession(session, response, "Session could not be verified");
            return;
        }
        if (!active) {
            log.debug("Rejecting request for revoked or expired session of user '{}'", username);
            rejectSession(session, response, "Session is no longer valid");
            return;
        }

        if (shouldTouch(session, now)) {
            boolean touched;
            try {
                touched = registry.touch(sessionId, now);
            } catch (RuntimeException e) {
                log.error("Could not record session activity for user '{}' — refusing request", username, e);
                rejectSession(session, response, "Session could not be verified");
                return;
            }
            if (!touched) {
                rejectSession(session, response, "Session is no longer valid");
                return;
            }
            session.setAttribute(SESSION_TOUCH_ATTRIBUTE, now.toEpochMilli());
        }

        filterChain.doFilter(request, response);
    }

    /**
     * Handles a change of authenticated principal within an existing session.
     *
     * @return {@code true} when processing may continue, {@code false} when the response has
     *         already been rejected
     */
    private boolean handleIdentitySwitch(HttpServletRequest request, HttpSession session,
                                         TenantAwareUserDetails tenantUser, String username,
                                         String oldSessionId, Instant now,
                                         HttpServletResponse response) throws IOException {

        log.warn("Authenticated principal changed within session '{}' (was '{}', now '{}') — "
                + "applying session fixation policy {}", oldSessionId,
                session.getAttribute(SESSION_PRINCIPAL_ATTRIBUTE), username, fixationPolicy);

        try {
            registry.revoke(oldSessionId);
        } catch (RuntimeException e) {
            log.warn("Could not revoke previous session record '{}'", oldSessionId, e);
        }

        if (fixationPolicy == TenantSessionFixationPolicy.INVALIDATE_SESSION) {
            rejectSession(session, response, "Session identity changed");
            return false;
        }
        if (fixationPolicy == TenantSessionFixationPolicy.CHANGE_SESSION_ID) {
            try {
                request.changeSessionId();
            } catch (RuntimeException e) {
                // Not every container/mock supports Servlet 3.1 id rotation; refusing is safer
                // than silently keeping a session id the attacker may have planted.
                log.error("Could not rotate session id — refusing request", e);
                rejectSession(session, response, "Session could not be secured");
                return false;
            }
        }

        HttpSession current = request.getSession(false);
        String newSessionId = current != null ? current.getId() : session.getId();
        try {
            registry.register(buildSession(newSessionId, tenantUser, username, request, now));
        } catch (RuntimeException e) {
            log.error("Could not register rotated session for user '{}'", username, e);
            rejectSession(session, response, "Session could not be secured");
            return false;
        }
        session.setAttribute(SESSION_PRINCIPAL_ATTRIBUTE, username);
        session.setAttribute(SESSION_TOUCH_ATTRIBUTE, now.toEpochMilli());
        return true;
    }

    private TenantSession buildSession(String sessionId, TenantAwareUserDetails tenantUser,
                                       String username, HttpServletRequest request, Instant now) {
        String ipAddress = request.getRemoteAddr();
        String userAgent = request.getHeader("User-Agent");
        if (userAgent != null && userAgent.length() > 512) {
            userAgent = userAgent.substring(0, 512);
        }
        Instant expiresAt = registry.getPolicy().absoluteExpiryFor(now);
        return TenantSession.create(sessionId, tenantUser.getTenantId(), username,
                now, expiresAt, ipAddress, userAgent);
    }

    private boolean shouldTouch(HttpSession session, Instant now) {
        if (!touchInterval.isZero() && !touchInterval.isNegative()) {
            Object lastTouch = session.getAttribute(SESSION_TOUCH_ATTRIBUTE);
            if (lastTouch instanceof Number number) {
                long elapsed = now.toEpochMilli() - number.longValue();
                if (elapsed >= 0 && elapsed < touchInterval.toMillis()) {
                    return false;
                }
            }
        }
        return true;
    }

    private void rejectSession(HttpSession session, HttpServletResponse response, String message)
            throws IOException {
        try {
            session.invalidate();
        } catch (IllegalStateException alreadyInvalidated) {
            // Nothing to invalidate.
        }
        SecurityContextHolder.clearContext();
        response.sendError(HttpServletResponse.SC_UNAUTHORIZED, message);
    }
}

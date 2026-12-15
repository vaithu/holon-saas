package com.holonplatform.multitenant.security.apikey;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.security.TenantAwareUserDetails;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Servlet filter that authenticates a machine request carrying an API key.
 *
 * <h2>What it does</h2>
 * <ol>
 *   <li>Reads the token from the configured header (default {@code X-API-Key}) or an
 *       {@code Authorization: Bearer hsk_...} header. A request with no credential passes
 *       through untouched, so interactive/Session authentication is unaffected.</li>
 *   <li>Parses {@code hsk_<prefix>.<tenantId>.<secret>}. A malformed token is rejected with
 *       {@code 401} (fail closed) — it is not treated as "no key".</li>
 *   <li>Resolves the tenant carried by the key: if {@link TenantContext} is already bound to a
 *       different tenant the request is rejected; otherwise the tenant is loaded through the
 *       {@link TenantDetailsLoader} and bound for the duration of the request (and cleared
 *       afterwards). A tenant that does not exist or is not {@code ACTIVE} is rejected.</li>
 *   <li>Verifies prefix, secret hash, expiry and revocation via {@link TenantApiKeyService}.
 *       Unknown, expired and revoked keys all produce the same {@code 401}.</li>
 *   <li>Sets a Spring Security {@link Authentication} whose principal is an
 *       {@link ApiKeyPrincipal} carrying only the key's scope permissions as authorities.</li>
 * </ol>
 *
 * <h2>Filter ordering</h2>
 * <p>Must run after tenant-core's tenant context filter ({@code -100}) so a tenant resolved from
 * the request (subdomain/header) is already available for the cross-tenant check, and after
 * Spring Security's filter chain ({@code -100}) so the security context can be set. The default
 * order is {@code -80}, before the principal fallback ({@code -60}) and isolation filter
 * ({@code -50}), which therefore validate this binding like any other authentication.
 *
 * <h2>No session state</h2>
 * <p>API key authentication is per-request and stateless: the security context is restored to
 * whatever it was before this filter ran when the request completes, so a key can never leak
 * into an unrelated request served by the same container thread.
 */
public class TenantApiKeyAuthenticationFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(TenantApiKeyAuthenticationFilter.class);

    /** Default header carrying the raw API key token. */
    public static final String DEFAULT_HEADER_NAME = "X-API-Key";

    private static final String BEARER_PREFIX = "Bearer ";

    private final TenantApiKeyService apiKeyService;
    private final TenantDetailsLoader tenantDetailsLoader;
    private final String headerName;
    private final Clock clock;

    public TenantApiKeyAuthenticationFilter(TenantApiKeyService apiKeyService,
                                            TenantDetailsLoader tenantDetailsLoader,
                                            String headerName) {
        this(apiKeyService, tenantDetailsLoader, headerName, Clock.systemUTC());
    }

    public TenantApiKeyAuthenticationFilter(TenantApiKeyService apiKeyService,
                                            TenantDetailsLoader tenantDetailsLoader,
                                            String headerName, Clock clock) {
        this.apiKeyService = Objects.requireNonNull(apiKeyService, "apiKeyService must not be null");
        this.tenantDetailsLoader = tenantDetailsLoader;
        this.headerName = headerName != null && !headerName.isBlank()
                ? headerName : DEFAULT_HEADER_NAME;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {

        String token = extractToken(request);
        if (token == null) {
            filterChain.doFilter(request, response);
            return;
        }

        Optional<ApiKeyToken.Parsed> parsedOpt = ApiKeyToken.parse(token);
        if (parsedOpt.isEmpty()) {
            reject(response, "Malformed API key");
            return;
        }
        ApiKeyToken.Parsed parsed = parsedOpt.get();

        Authentication previousAuthentication = SecurityContextHolder.getContext().getAuthentication();
        boolean boundTenantHere = false;
        boolean setAuthenticationHere = false;
        try {
            Optional<TenantDetails> boundTenant = TenantContext.get();
            if (boundTenant.isPresent()) {
                if (!boundTenant.get().tenantId().equals(parsed.tenantId())) {
                    log.warn("API key authentication refused: key belongs to tenant '{}' but request "
                            + "is bound to tenant '{}'", parsed.tenantId(), boundTenant.get().tenantId());
                    reject(response, "Invalid API key");
                    return;
                }
            } else {
                TenantDetails tenant = loadTenant(parsed.tenantId());
                if (tenant == null) {
                    reject(response, "Invalid API key");
                    return;
                }
                TenantContext.set(tenant);
                boundTenantHere = true;
            }

            if (previousAuthentication != null
                    && previousAuthentication.isAuthenticated()
                    && !(previousAuthentication instanceof AnonymousAuthenticationToken)
                    && previousAuthentication.getPrincipal() instanceof TenantAwareUserDetails existing
                    && !existing.getTenantId().equals(parsed.tenantId())) {
                log.warn("API key authentication refused: an authenticated principal from tenant '{}' "
                        + "is already present on a request using a key for tenant '{}'",
                        existing.getTenantId(), parsed.tenantId());
                reject(response, "Invalid API key");
                return;
            }

            Instant now = clock.instant();
            Optional<TenantApiKey> keyOpt = apiKeyService.authenticate(
                    parsed.tenantId(), parsed.prefix(), parsed.secret(), now);
            if (keyOpt.isEmpty()) {
                log.debug("API key authentication refused for tenant '{}' prefix '{}'",
                        parsed.tenantId(), parsed.prefix());
                reject(response, "Invalid API key");
                return;
            }

            TenantApiKey key = keyOpt.get();
            try {
                apiKeyService.touchLastUsed(parsed.tenantId(), key.getPrefix());
            } catch (RuntimeException e) {
                // Last-used tracking is observability, not authentication: never fail auth on it.
                log.debug("Could not update last-used timestamp for API key '{}'", key.getPrefix(), e);
            }

            TenantDetails tenantDetails = TenantContext.require();
            ApiKeyPrincipal principal = new ApiKeyPrincipal(key, tenantDetails);
            Authentication authentication = new UsernamePasswordAuthenticationToken(
                    principal, null, principal.getAuthorities());
            SecurityContextHolder.getContext().setAuthentication(authentication);
            setAuthenticationHere = true;

            log.debug("Authenticated API key '{}' for tenant '{}' as '{}' (scopes: {})",
                    key.getPrefix(), parsed.tenantId(), principal.getUsername(), principal.getScopes());
            filterChain.doFilter(request, response);
        } finally {
            if (setAuthenticationHere) {
                SecurityContextHolder.getContext().setAuthentication(previousAuthentication);
            }
            if (boundTenantHere) {
                TenantContext.clear();
            }
        }
    }

    /**
     * Extracts the raw token from the configured header or an {@code Authorization: Bearer}
     * header. Returns {@code null} when the request carries no API key credential at all.
     */
    private String extractToken(HttpServletRequest request) {
        String header = request.getHeader(headerName);
        if (header != null && !header.isBlank()) {
            return header.trim();
        }
        String authorization = request.getHeader("Authorization");
        if (authorization != null && !authorization.isBlank()) {
            String trimmed = authorization.trim();
            if (trimmed.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
                String candidate = trimmed.substring(BEARER_PREFIX.length()).trim();
                // Only treat bearer tokens that look like our API keys as API-key credentials;
                // a JWT bearer token belongs to the application's own JWT filter.
                if (candidate.startsWith(ApiKeyToken.PREFIX_MARKER)) {
                    return candidate;
                }
            }
        }
        return null;
    }

    private TenantDetails loadTenant(String tenantId) {
        if (tenantDetailsLoader == null) {
            log.warn("API key presented for tenant '{}' but no TenantDetailsLoader is available — "
                    + "refusing to bind an unverified tenant", tenantId);
            return null;
        }
        try {
            TenantDetails tenant = tenantDetailsLoader.load(tenantId);
            if (tenant == null) {
                return null;
            }
            if (!tenant.isActive()) {
                log.warn("API key authentication refused: tenant '{}' is not active (status: {})",
                        tenantId, tenant.status());
                return null;
            }
            return tenant;
        } catch (RuntimeException e) {
            log.warn("API key authentication refused: could not load tenant '{}'", tenantId, e);
            return null;
        }
    }

    private static void reject(HttpServletResponse response, String message) throws IOException {
        response.setHeader("WWW-Authenticate", "Bearer");
        response.sendError(HttpServletResponse.SC_UNAUTHORIZED, message);
    }
}

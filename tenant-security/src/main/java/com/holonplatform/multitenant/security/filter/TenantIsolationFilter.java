package com.holonplatform.multitenant.security.filter;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.security.TenantIdExtractor;
import com.holonplatform.multitenant.security.event.CrossTenantAccessAttemptEvent;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Servlet filter that validates cross-tenant isolation after Spring Security
 * has authenticated the user.
 *
 * <h2>What it does</h2>
 * <p>The filter is <strong>fail closed</strong>: for every authenticated request (anonymous
 * authentication is treated as unauthenticated and passes through untouched) it requires the
 * request to prove that the authenticated principal belongs to the tenant bound to the request.
 * Concretely:
 * <ul>
 *   <li>If no tenant is bound in {@link TenantContext}, or the configured
 *       {@link TenantIdExtractor} cannot resolve a tenant from the authentication (for example a
 *       custom {@code UserDetails}, or a JWT principal that is not {@code TenantAwareUserDetails}),
 *       the request is rejected with HTTP {@code 403 Forbidden}.</li>
 *   <li>If the user's tenant and the request's tenant differ, the request is rejected with HTTP
 *       {@code 403 Forbidden} and a {@link CrossTenantAccessAttemptEvent} is published.</li>
 *   <li>Requests whose URI matches one of the configured
 *       {@code holon.tenant.security.isolation-exempt-paths} Ant-style patterns bypass the check
 *       entirely.</li>
 * </ul>
 *
 * <h2>Why this matters</h2>
 * <p>A fail-open filter let an authenticated principal whose tenant could not be extracted — or a
 * request with a lost tenant context — reach another tenant's data. Failing closed turns every
 * unprovable request into a rejection that the application can audit.
 *
 * <h2>Enforcement flag</h2>
 * <p>{@link #setEnforced(boolean)} keeps its original meaning: when {@code true} (the default) a
 * violation yields HTTP {@code 403} and the chain is not invoked; when {@code false} the violation
 * is only logged and published as an event, and the request continues.
 *
 * <h2>Filter ordering</h2>
 * <p>Must run <em>after</em> Spring Security's authentication filters and <em>after</em>
 * {@link com.holonplatform.multitenant.filter.TenantContextFilter}. The default
 * order is {@code -50} (after tenant-core's default of {@code -100}).
 */
public class TenantIsolationFilter extends OncePerRequestFilter {

	private static final Logger log = LoggerFactory.getLogger(TenantIsolationFilter.class);

	private final TenantIdExtractor tenantIdExtractor;
	private final AntPathMatcher pathMatcher = new AntPathMatcher();

	/** Controls whether violations cause a 403 (true) or just a warning log (false). */
	private boolean enforced = true;

	private ApplicationEventPublisher eventPublisher;

	/** Ant-style paths that bypass the isolation check entirely. Empty by default (fail closed). */
	private List<String> exemptPaths = new ArrayList<>();

	/**
	 * Creates the filter.
	 *
	 * @param tenantIdExtractor extracts the authenticated user's tenant ID; must not be null
	 */
	public TenantIsolationFilter(TenantIdExtractor tenantIdExtractor) {
		this.tenantIdExtractor = Objects.requireNonNull(tenantIdExtractor, "tenantIdExtractor must not be null");
	}

	public TenantIsolationFilter(TenantIdExtractor tenantIdExtractor, List<String> exemptPaths) {
		this(tenantIdExtractor);
		setExemptPaths(exemptPaths);
	}

	public void setEnforced(boolean enforced)                         { this.enforced = enforced; }
	public void setEventPublisher(ApplicationEventPublisher publisher) { this.eventPublisher = publisher; }

	/** Configures Ant-style paths that are exempt from the isolation check. */
	public void setExemptPaths(List<String> exemptPaths) {
		this.exemptPaths = exemptPaths == null ? new ArrayList<>() : new ArrayList<>(exemptPaths);
	}

	/** Alias matching the {@code holon.tenant.security.isolation-exempt-paths} property name. */
	public void setIsolationExemptPaths(List<String> exemptPaths) {
		setExemptPaths(exemptPaths);
	}

	public List<String> getExemptPaths() {
		return List.copyOf(exemptPaths);
	}

	// -------------------------------------------------------------------------
	// Filter logic
	// -------------------------------------------------------------------------

	@Override
	protected void doFilterInternal(HttpServletRequest request,
			HttpServletResponse response,
			FilterChain filterChain) throws ServletException, IOException {

		Authentication auth = SecurityContextHolder.getContext().getAuthentication();

		if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken) {
			// No authenticated user — nothing to check
			filterChain.doFilter(request, response);
			return;
		}

		if (isExempt(request)) {
			filterChain.doFilter(request, response);
			return;
		}

		Optional<String> userTenantOpt = tenantIdExtractor.extract(auth);
		Optional<String> ctxTenantOpt  = TenantContext.currentTenantId();

		if (userTenantOpt.isEmpty() || ctxTenantOpt.isEmpty()) {
			// Fail closed: an authenticated request that cannot prove which tenant it belongs to
			// must not reach tenant-scoped code. Publish the same alert as a mismatch.
			String userTenant    = userTenantOpt.orElse("unknown");
			String contextTenant = ctxTenantOpt.orElse("unknown");
			logAndPublish(auth, userTenant, contextTenant, request, "tenant isolation could not be proven");
			if (enforced) {
				response.sendError(HttpServletResponse.SC_FORBIDDEN,
						"Access denied: the tenant of your account could not be verified for this request.");
				return;
			}
			filterChain.doFilter(request, response);
			return;
		}

		String userTenant    = userTenantOpt.get();
		String contextTenant = ctxTenantOpt.get();

		if (!userTenant.equalsIgnoreCase(contextTenant)) {
			logAndPublish(auth, userTenant, contextTenant, request, "cross-tenant access attempt");

			if (enforced) {
				response.sendError(HttpServletResponse.SC_FORBIDDEN,
						"Cross-tenant access denied: your account does not belong to this tenant.");
				return;
			}
		}

		filterChain.doFilter(request, response);
	}

	// -------------------------------------------------------------------------
	// Helpers
	// -------------------------------------------------------------------------

	private boolean isExempt(HttpServletRequest request) {
		if (exemptPaths.isEmpty()) {
			return false;
		}
		String path = request.getRequestURI();
		String contextPath = request.getContextPath();
		if (path != null && contextPath != null && !contextPath.isEmpty() && path.startsWith(contextPath)) {
			path = path.substring(contextPath.length());
		}
		for (String pattern : exemptPaths) {
			if (pattern != null && !pattern.isBlank() && path != null && pathMatcher.match(pattern, path)) {
				return true;
			}
		}
		return false;
	}

	private void logAndPublish(Authentication auth, String userTenant, String contextTenant,
			HttpServletRequest request, String reason) {

		String username = auth.getName();
		log.warn("Tenant isolation rejection ({}): user '{}' (tenant '{}') requested tenant '{}' at '{}'",
				reason, username, userTenant, contextTenant, request.getRequestURI());

		if (eventPublisher != null) {
			try {
				eventPublisher.publishEvent(new CrossTenantAccessAttemptEvent(
						this, userTenant, contextTenant, request.getRequestURI(), username));
			} catch (Exception e) {
				log.debug("Failed to publish CrossTenantAccessAttemptEvent", e);
			}
		}
	}
}

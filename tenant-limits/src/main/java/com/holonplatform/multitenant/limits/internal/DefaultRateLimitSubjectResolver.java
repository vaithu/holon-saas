package com.holonplatform.multitenant.limits.internal;

import com.holonplatform.multitenant.limits.RateLimitSubjectResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;
import java.util.Optional;

/**
 * Default {@link RateLimitSubjectResolver}: reads the authenticated user from Spring Security
 * and the client IP from the current servlet request.
 *
 * <p>Both are <em>optional</em> dependencies of this module, so both are accessed reflectively
 * rather than through compile-time references: {@code tenant-limits} must stay usable in a
 * non-web, non-security application (a message consumer, a CLI). Anything missing — no Security
 * on the classpath, no authentication, no bound request — resolves to
 * {@link Optional#empty()}, which makes the caller charge the tenant bucket instead of failing
 * the request.
 *
 * <p>Only the container's remote address is used for the IP bucket; {@code X-Forwarded-For} is
 * client-controlled and trusting it would let a caller pick a fresh bucket per request by
 * changing one header.
 *
 * @since 1.1.0
 */
public class DefaultRateLimitSubjectResolver implements RateLimitSubjectResolver {

    private static final Logger log = LoggerFactory.getLogger(DefaultRateLimitSubjectResolver.class);

    private static final String SECURITY_CONTEXT_HOLDER =
            "org.springframework.security.core.context.SecurityContextHolder";
    private static final String SECURITY_CONTEXT =
            "org.springframework.security.core.context.SecurityContext";
    private static final String AUTHENTICATION =
            "org.springframework.security.core.Authentication";
    private static final String REQUEST_CONTEXT_HOLDER =
            "org.springframework.web.context.request.RequestContextHolder";
    private static final String SERVLET_REQUEST_ATTRIBUTES =
            "org.springframework.web.context.request.ServletRequestAttributes";
    private static final String SERVLET_REQUEST = "jakarta.servlet.http.HttpServletRequest";

    /**
     * Name Spring Security gives an unauthenticated principal. Treating it as a subject would
     * put every anonymous visitor of a tenant into one bucket that they would then exhaust for
     * each other; falling back to the tenant bucket is the accurate answer.
     */
    private static final String ANONYMOUS_USER = "anonymousUser";

    @Override
    public Optional<String> currentUser() {
        try {
            Class<?> holder = Class.forName(SECURITY_CONTEXT_HOLDER);
            Object context = holder.getMethod("getContext").invoke(null);
            if (context == null) {
                return Optional.empty();
            }
            // Invoke through the public interface types: the concrete SecurityContext /
            // Authentication implementations are not always public, and calling a public method
            // on a non-public implementation class throws IllegalAccessException.
            Class<?> contextType = Class.forName(SECURITY_CONTEXT);
            Method getAuthentication = contextType.getMethod("getAuthentication");
            Object authentication = getAuthentication.invoke(context);
            if (authentication == null) {
                return Optional.empty();
            }
            Class<?> authenticationType = Class.forName(AUTHENTICATION);
            Method getName = authenticationType.getMethod("getName");
            Object name = getName.invoke(authentication);
            if (name == null) {
                return Optional.empty();
            }
            String user = name.toString();
            if (user.isBlank() || ANONYMOUS_USER.equals(user)) {
                return Optional.empty();
            }
            return Optional.of(user);
        } catch (ClassNotFoundException e) {
            log.debug("Spring Security not available; per-user rate limits fall back to the tenant bucket");
            return Optional.empty();
        } catch (ReflectiveOperationException | RuntimeException e) {
            log.debug("Could not resolve the current user for rate limiting: {}", e.getMessage());
            return Optional.empty();
        }
    }

    @Override
    public Optional<String> currentIpAddress() {
        try {
            Class<?> holder = Class.forName(REQUEST_CONTEXT_HOLDER);
            Object attributes = holder.getMethod("getRequestAttributes").invoke(null);
            if (attributes == null) {
                return Optional.empty();
            }
            Class<?> attributesType = Class.forName(SERVLET_REQUEST_ATTRIBUTES);
            if (!attributesType.isInstance(attributes)) {
                return Optional.empty();
            }
            Object request = attributesType.getMethod("getRequest").invoke(attributes);
            if (request == null) {
                return Optional.empty();
            }
            Class<?> requestType = Class.forName(SERVLET_REQUEST);
            if (!requestType.isInstance(request)) {
                return Optional.empty();
            }
            Method remoteAddr = requestType.getMethod("getRemoteAddr");
            Object value = remoteAddr.invoke(request);
            return value != null && !value.toString().isBlank()
                    ? Optional.of(value.toString()) : Optional.empty();
        } catch (ClassNotFoundException e) {
            log.debug("Spring Web not available; per-IP rate limits fall back to the tenant bucket");
            return Optional.empty();
        } catch (ReflectiveOperationException | RuntimeException e) {
            log.debug("Could not resolve the client IP address for rate limiting: {}", e.getMessage());
            return Optional.empty();
        }
    }
}

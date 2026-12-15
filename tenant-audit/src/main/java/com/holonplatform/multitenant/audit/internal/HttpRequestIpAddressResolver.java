package com.holonplatform.multitenant.audit.internal;

import com.holonplatform.multitenant.audit.IpAddressResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Method;

/**
 * {@link IpAddressResolver} that reads the remote address of the current servlet request.
 *
 * <p>Spring Web is an <em>optional</em> dependency of this module (a large part of the audit
 * trail is written outside a request thread), so the request context is accessed reflectively
 * instead of through a compile-time reference to {@code RequestContextHolder}. When Spring Web
 * is absent, or when the current thread is not serving a request, this resolver returns
 * {@code null} — never an exception.
 *
 * <p>Only the servlet container's remote address is reported. Forwarding headers such as
 * {@code X-Forwarded-For} are deliberately <em>not</em> trusted: they are client-controlled, and
 * an audit record that can be pointed at an arbitrary IP address by the caller is worse than one
 * that records the proxy's address.
 */
public class HttpRequestIpAddressResolver implements IpAddressResolver {

    private static final Logger log = LoggerFactory.getLogger(HttpRequestIpAddressResolver.class);

    private static final String REQUEST_CONTEXT_HOLDER = "org.springframework.web.context.request.RequestContextHolder";
    private static final String SERVLET_REQUEST_ATTRIBUTES = "org.springframework.web.context.request.ServletRequestAttributes";
    private static final String SERVLET_REQUEST = "jakarta.servlet.http.HttpServletRequest";

    @Override
    public String resolveIpAddress() {
        try {
            Class<?> holder = Class.forName(REQUEST_CONTEXT_HOLDER);
            Object attributes = holder.getMethod("getRequestAttributes").invoke(null);
            if (attributes == null) {
                return null;
            }
            Class<?> attributesType = Class.forName(SERVLET_REQUEST_ATTRIBUTES);
            if (!attributesType.isInstance(attributes)) {
                return null;
            }
            Object request = attributesType.getMethod("getRequest").invoke(attributes);
            if (request == null) {
                return null;
            }
            Class<?> requestType = Class.forName(SERVLET_REQUEST);
            if (!requestType.isInstance(request)) {
                return null;
            }
            Method remoteAddr = requestType.getMethod("getRemoteAddr");
            Object value = remoteAddr.invoke(request);
            return value != null ? value.toString() : null;
        } catch (ClassNotFoundException e) {
            // Spring Web is not on the classpath — there is no request to describe.
            log.debug("Spring Web not available; audit entries will carry no client IP address");
            return null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            log.debug("Could not read the client IP address from the current request: {}", e.getMessage());
            return null;
        }
    }
}

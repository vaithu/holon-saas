package com.holonplatform.multitenant.security.session;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.security.TenantUserDetails;
import com.holonplatform.multitenant.security.testing.MutableClock;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link TenantSessionValidationFilter}.
 */
class TenantSessionValidationFilterTest {

    private static final String TENANT = "acme";

    private MutableClock clock;
    private InMemoryTenantSessionRegistry registry;
    private TenantDetails tenant;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        tenant = TenantDetails.builder(TENANT).build();
        registry = new InMemoryTenantSessionRegistry(clock,
                new TenantSessionPolicy(Duration.ofMinutes(30), Duration.ofHours(12), 5));
        SecurityContextHolder.clearContext();
        TenantContext.clear();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        TenantContext.clear();
    }

    private void authenticateAs(String username) {
        TenantUserDetails user = TenantUserDetails.builder(username, tenant).build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities()));
    }

    private TenantSessionValidationFilter filter(TenantSessionFixationPolicy policy,
                                                 Duration touchInterval) {
        return new TenantSessionValidationFilter(registry, policy, touchInterval, clock);
    }

    private MockHttpServletRequest authenticatedRequest(MockHttpSession session) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        if (session != null) {
            request.setSession(session);
        }
        return request;
    }

    @Test
    void firstAuthenticatedRequestRegistersSession() throws Exception {
        authenticateAs("u1@acme");
        MockHttpSession session = new MockHttpSession();
        MockHttpServletRequest request = authenticatedRequest(session);
        AtomicInteger calls = new AtomicInteger();

        filter(TenantSessionFixationPolicy.CHANGE_SESSION_ID, Duration.ofSeconds(60))
                .doFilter(request, new MockHttpServletResponse(), (req, res) -> calls.incrementAndGet());

        assertThat(calls.get()).isEqualTo(1);
        TenantSession stored = registry.find(session.getId()).orElseThrow();
        assertThat(stored.tenantId()).isEqualTo(TENANT);
        assertThat(stored.userId()).isEqualTo("u1@acme");
        assertThat(session.getAttribute(TenantSessionValidationFilter.SESSION_PRINCIPAL_ATTRIBUTE))
                .isEqualTo("u1@acme");
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
    }

    @Test
    void revokedSessionIsRejectedAndSecurityContextCleared() throws Exception {
        authenticateAs("u1@acme");
        MockHttpSession session = new MockHttpSession();
        FilterChain chain = (req, res) -> { };

        filter(TenantSessionFixationPolicy.CHANGE_SESSION_ID, Duration.ofSeconds(60))
                .doFilter(authenticatedRequest(session), new MockHttpServletResponse(), chain);
        registry.revoke(session.getId());

        MockHttpServletRequest second = authenticatedRequest(session);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicInteger calls = new AtomicInteger();
        filter(TenantSessionFixationPolicy.CHANGE_SESSION_ID, Duration.ofSeconds(60))
                .doFilter(second, response, (req, res) -> calls.incrementAndGet());

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(calls.get()).isZero();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void idleExpiredSessionIsRejected() throws Exception {
        authenticateAs("u1@acme");
        MockHttpSession session = new MockHttpSession();
        TenantSessionValidationFilter filter =
                filter(TenantSessionFixationPolicy.CHANGE_SESSION_ID, Duration.ofSeconds(60));
        filter.doFilter(authenticatedRequest(session), new MockHttpServletResponse(), (req, res) -> { });

        clock.advance(Duration.ofMinutes(31));
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicInteger calls = new AtomicInteger();
        filter.doFilter(authenticatedRequest(session), response, (req, res) -> calls.incrementAndGet());

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(calls.get()).isZero();
    }

    @Test
    void lastAccessWritesAreThrottledByTouchInterval() throws Exception {
        authenticateAs("u1@acme");
        MockHttpSession session = new MockHttpSession();
        TenantSessionValidationFilter filter =
                filter(TenantSessionFixationPolicy.CHANGE_SESSION_ID, Duration.ofSeconds(60));
        Instant t0 = clock.instant();

        filter.doFilter(authenticatedRequest(session), new MockHttpServletResponse(), (req, res) -> { });
        assertThat(registry.find(session.getId()).orElseThrow().lastAccessedAt()).isEqualTo(t0);

        clock.advance(Duration.ofSeconds(30));
        filter.doFilter(authenticatedRequest(session), new MockHttpServletResponse(), (req, res) -> { });
        assertThat(registry.find(session.getId()).orElseThrow().lastAccessedAt()).isEqualTo(t0);

        clock.advance(Duration.ofSeconds(31));
        filter.doFilter(authenticatedRequest(session), new MockHttpServletResponse(), (req, res) -> { });
        assertThat(registry.find(session.getId()).orElseThrow().lastAccessedAt())
                .isEqualTo(clock.instant());
    }

    @Test
    void identitySwitchRevokesOldRecordAndRebindsWithNonePolicy() throws Exception {
        authenticateAs("u1@acme");
        MockHttpSession session = new MockHttpSession();
        TenantSessionValidationFilter filter =
                filter(TenantSessionFixationPolicy.NONE, Duration.ofSeconds(60));
        filter.doFilter(authenticatedRequest(session), new MockHttpServletResponse(), (req, res) -> { });

        authenticateAs("u2@acme");
        AtomicInteger calls = new AtomicInteger();
        filter.doFilter(authenticatedRequest(session), new MockHttpServletResponse(),
                (req, res) -> calls.incrementAndGet());

        assertThat(calls.get()).isEqualTo(1);
        TenantSession rebind = registry.find(session.getId()).orElseThrow();
        assertThat(rebind.userId()).isEqualTo("u2@acme");
        assertThat(rebind.isRevoked()).isFalse();
        assertThat(session.getAttribute(TenantSessionValidationFilter.SESSION_PRINCIPAL_ATTRIBUTE))
                .isEqualTo("u2@acme");
    }

    @Test
    void identitySwitchWithInvalidatePolicyIsRejected() throws Exception {
        authenticateAs("u1@acme");
        MockHttpSession session = new MockHttpSession();
        TenantSessionValidationFilter filter =
                filter(TenantSessionFixationPolicy.INVALIDATE_SESSION, Duration.ofSeconds(60));
        filter.doFilter(authenticatedRequest(session), new MockHttpServletResponse(), (req, res) -> { });

        authenticateAs("u2@acme");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicInteger calls = new AtomicInteger();
        filter.doFilter(authenticatedRequest(session), response, (req, res) -> calls.incrementAndGet());

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(calls.get()).isZero();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void unauthenticatedNonTenantPrincipalAndStatelessRequestsPassThrough() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        FilterChain chain = (req, res) -> calls.incrementAndGet();
        TenantSessionValidationFilter filter =
                filter(TenantSessionFixationPolicy.CHANGE_SESSION_ID, Duration.ofSeconds(60));

        // unauthenticated
        filter.doFilter(authenticatedRequest(new MockHttpSession()),
                new MockHttpServletResponse(), chain);

        // non-tenant principal
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("plain-user", null, java.util.List.of()));
        filter.doFilter(authenticatedRequest(new MockHttpSession()),
                new MockHttpServletResponse(), chain);

        // authenticated tenant user but no HTTP session (stateless bearer)
        authenticateAs("u1@acme");
        filter.doFilter(authenticatedRequest(null), new MockHttpServletResponse(), chain);

        assertThat(calls.get()).isEqualTo(3);
    }
}

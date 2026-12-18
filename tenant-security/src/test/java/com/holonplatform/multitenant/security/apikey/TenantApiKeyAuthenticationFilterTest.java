package com.holonplatform.multitenant.security.apikey;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.security.testing.MutableClock;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests {@link TenantApiKeyAuthenticationFilter}.
 */
class TenantApiKeyAuthenticationFilterTest {

    private static final String TENANT = "acme";

    private MutableClock clock;
    private DefaultTenantApiKeyService service;
    private TenantDetailsLoader loader;
    private TenantApiKeyAuthenticationFilter filter;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
        clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        service = new DefaultTenantApiKeyService(new InMemoryTenantApiKeyStore(), clock, event -> { });
        loader = mock(TenantDetailsLoader.class);
        when(loader.load(TENANT)).thenReturn(TenantDetails.builder(TENANT).name("Acme").build());
        filter = new TenantApiKeyAuthenticationFilter(service, loader, "X-API-Key", clock);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    private ApiKeyCreated createKey(Set<String> scopes, Instant expiresAt) {
        // Key management is tenant-scoped, so the tenant is bound for the setup call only: the
        // filter tests below deliberately start with no tenant bound.
        TenantContext.set(TenantDetails.builder(TENANT).build());
        try {
            return service.create(TENANT, "Bot key", "reporting-bot", scopes, expiresAt);
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    void authenticatesKeyBindsTenantAndExposesOnlyScopes() throws Exception {
        ApiKeyCreated created = createKey(Set.of("REPORTS_READ", "customer-details:READ"), null);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-API-Key", created.token());
        MockHttpServletResponse response = new MockHttpServletResponse();

        AtomicReference<Authentication> capturedAuth = new AtomicReference<>();
        AtomicReference<TenantDetails> capturedTenant = new AtomicReference<>();
        AtomicInteger chainCalls = new AtomicInteger();
        FilterChain chain = (req, res) -> {
            chainCalls.incrementAndGet();
            capturedAuth.set(SecurityContextHolder.getContext().getAuthentication());
            capturedTenant.set(TenantContext.get().orElse(null));
        };

        filter.doFilter(request, response, chain);

        assertThat(chainCalls.get()).isEqualTo(1);
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(capturedTenant.get()).isNotNull();
        assertThat(capturedTenant.get().tenantId()).isEqualTo(TENANT);

        Authentication authentication = capturedAuth.get();
        assertThat(authentication).isNotNull();
        assertThat(authentication.isAuthenticated()).isTrue();
        assertThat(authentication.getPrincipal()).isInstanceOf(ApiKeyPrincipal.class);
        ApiKeyPrincipal principal = (ApiKeyPrincipal) authentication.getPrincipal();
        assertThat(principal.getTenantId()).isEqualTo(TENANT);
        assertThat(principal.getUsername()).isEqualTo("service:reporting-bot");
        assertThat(principal.getKeyPrefix()).isEqualTo(created.prefix());
        assertThat(principal.getScopes())
                .containsExactlyInAnyOrder("REPORTS_READ", "customer-details:READ");
        assertThat(authentication.getAuthorities())
                .extracting(a -> a.getAuthority())
                .containsExactlyInAnyOrder("REPORTS_READ", "customer-details:READ");

        // Request state must not leak after the filter chain completes.
        assertThat(TenantContext.get()).isEmpty();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();

        // Last-used tracking is updated by the filter. The lookup itself is tenant-scoped, so the
        // tenant is bound for the assertion only — the filter left no tenant behind.
        TenantContext.set(TenantDetails.builder(TENANT).build());
        try {
            assertThat(service.find(TENANT, created.prefix()).orElseThrow().getLastUsedAt())
                    .isEqualTo(clock.instant());
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    void acceptsBearerHeaderContainingApiKey() throws Exception {
        ApiKeyCreated created = createKey(Set.of("A"), null);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + created.token());
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicInteger calls = new AtomicInteger();
        FilterChain chain = (req, res) -> calls.incrementAndGet();

        filter.doFilter(request, response, chain);

        assertThat(calls.get()).isEqualTo(1);
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void ignoresNonApiKeyBearerTokenAndMissingCredential() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer eyJhbGciOiJIUzI1NiJ9.payload.signature");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicInteger calls = new AtomicInteger();
        FilterChain chain = (req, res) -> calls.incrementAndGet();

        filter.doFilter(request, response, chain);
        filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), chain);

        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void rejectsMalformedUnknownExpiredAndRevokedKeys() throws Exception {
        ApiKeyCreated expired = createKey(Set.of("A"), clock.instant().plusSeconds(30));
        clock.advance(Duration.ofSeconds(31));

        ApiKeyCreated revoked = createKey(Set.of("A"), null);
        // Key management is tenant-scoped, so the tenant is bound for the setup call only.
        TenantContext.set(TenantDetails.builder(TENANT).build());
        try {
            service.revoke(TENANT, revoked.prefix());
        } finally {
            TenantContext.clear();
        }

        String[] badTokens = {
                "malformed",
                ApiKeyToken.format(TENANT, ApiKeyToken.newVisiblePrefix(), ApiKeyToken.newSecret()),
                expired.token(),
                revoked.token()
        };
        for (String token : badTokens) {
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.addHeader("X-API-Key", token);
            MockHttpServletResponse response = new MockHttpServletResponse();
            AtomicInteger calls = new AtomicInteger();
            FilterChain chain = (req, res) -> calls.incrementAndGet();

            filter.doFilter(request, response, chain);

            assertThat(response.getStatus()).isEqualTo(401);
            assertThat(calls.get()).isZero();
        }
    }

    @Test
    void rejectsKeyWhoseTenantDoesNotMatchBoundTenant() throws Exception {
        ApiKeyCreated created = createKey(Set.of("A"), null);
        TenantContext.set(TenantDetails.builder("other").build());
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-API-Key", created.token());
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicInteger calls = new AtomicInteger();

        filter.doFilter(request, response, (req, res) -> calls.incrementAndGet());

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(calls.get()).isZero();
        assertThat(TenantContext.currentTenantId()).contains("other");
    }

    @Test
    void rejectsWhenNoLoaderAndNoBoundTenant() throws Exception {
        ApiKeyCreated created = createKey(Set.of("A"), null);
        TenantApiKeyAuthenticationFilter noLoaderFilter =
                new TenantApiKeyAuthenticationFilter(service, null, "X-API-Key", clock);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-API-Key", created.token());
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicInteger calls = new AtomicInteger();

        noLoaderFilter.doFilter(request, response, (req, res) -> calls.incrementAndGet());

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(calls.get()).isZero();
    }

    @Test
    void rejectsInactiveTenant() throws Exception {
        ApiKeyCreated created = createKey(Set.of("A"), null);
        when(loader.load(TENANT)).thenReturn(
                TenantDetails.builder(TENANT).status(TenantStatus.SUSPENDED).build());
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-API-Key", created.token());
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicInteger calls = new AtomicInteger();

        filter.doFilter(request, response, (req, res) -> calls.incrementAndGet());

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(calls.get()).isZero();
    }

    @Test
    void rejectsWhenTenantCannotBeLoaded() throws Exception {
        ApiKeyCreated created = createKey(Set.of("A"), null);
        when(loader.load(TENANT)).thenThrow(new IllegalStateException("lookup failed"));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-API-Key", created.token());
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicInteger calls = new AtomicInteger();

        filter.doFilter(request, response, (req, res) -> calls.incrementAndGet());

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(calls.get()).isZero();
    }
}

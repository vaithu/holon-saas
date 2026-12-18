package com.holonplatform.multitenant.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.demo.config.PlatformAdmin;
import com.holonplatform.multitenant.security.config.TenantSecurityProperties;
import com.holonplatform.multitenant.security.filter.TenantIsolationFilter;

/**
 * The platform operator is a plain Spring Security {@code User} with no tenant, so
 * {@code TenantIsolationFilter} — which fails closed for any authenticated request whose principal
 * carries no tenant — answers 403 for every {@code /admin/**} request unless those paths are
 * explicitly exempt.
 *
 * <p>The admin feature tests are service-level and therefore cannot see this: the guard lives in
 * a servlet filter, so the only way to catch it is to run the filter the application actually
 * registered, with the principal the application actually authenticates. That is what this test
 * does. It also pins the other half of the decision: a tenant-less request outside the admin
 * console must still be refused, or the exemption would have become a blanket bypass.
 */
@SpringBootTest
class SaasDemoAdminAccessTest {

    @Autowired private ApplicationContext        context;
    @Autowired private TenantSecurityProperties  securityProperties;

    @BeforeEach
    void signInAsThePlatformOperator() {
        // No tenant bound either: the operator's requests never resolve one, which is exactly
        // what makes the isolation filter fail closed for them without the exemption.
        TenantContext.clear();

        // The operator principal as DemoUserDetailsService builds it: a plain User with the
        // PLATFORM_ADMIN role and no tenant at all.
        User operator = new User(PlatformAdmin.EMAIL, "n/a",
                List.of(new SimpleGrantedAuthority("ROLE_" + PlatformAdmin.ROLE)));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(operator, "n/a", operator.getAuthorities()));
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
        TenantContext.clear();
    }

    @Test
    void theAdminConsoleIsExemptFromTheIsolationCheck() throws Exception {
        // The exemption has to come from configuration, not from a default: the properties are
        // read from application.yml and handed to the filter by the auto-configuration.
        assertThat(securityProperties.getIsolationExemptPaths()).contains("/admin", "/admin/**");
        assertThat(isolationFilter().getExemptPaths())
                .containsExactlyElementsOf(securityProperties.getIsolationExemptPaths());

        assertThat(chainReached("/admin")).isTrue();
        assertThat(chainReached("/admin/tenants")).isTrue();
        assertThat(chainReached("/admin/billing")).isTrue();
    }

    @Test
    void aTenantlessPrincipalIsStillRefusedOutsideTheAdminConsole() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/sales");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean reached = new AtomicBoolean();

        isolationFilter().doFilter(request, response, (req, res) -> reached.set(true));

        assertThat(reached).isFalse();
        assertThat(response.getStatus()).isEqualTo(403);
    }

    private boolean chainReached(String uri) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean reached = new AtomicBoolean();

        isolationFilter().doFilter(request, response, (req, res) -> reached.set(true));

        return reached.get();
    }

    /**
     * The filter as the application registered it — retrieved from the registration bean rather
     * than built fresh, because a hand-built filter would not prove the property reached it.
     */
    @SuppressWarnings("unchecked")
    private TenantIsolationFilter isolationFilter() {
        FilterRegistrationBean<TenantIsolationFilter> registration =
                (FilterRegistrationBean<TenantIsolationFilter>) context.getBean("tenantIsolationFilterRegistration");
        return registration.getFilter();
    }
}

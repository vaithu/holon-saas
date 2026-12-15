package com.holonplatform.multitenant.permissions.audit;

import com.holonplatform.multitenant.permissions.SystemPermissionContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link AuditActors}: bootstrap code must be attributed to {@code system} even when an
 * unrelated authentication is present on the thread.
 */
class AuditActorsTest {

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void reportsSystemWhenNothingIsAuthenticated() {
        assertThat(AuditActors.currentActor()).isEqualTo("system");
    }

    @Test
    void reportsTheAuthenticatedPrincipalName() {
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken("alice@acme.com", "n/a", "ROLE_ADMIN"));

        assertThat(AuditActors.currentActor()).isEqualTo("alice@acme.com");
    }

    @Test
    void reportsSystemForAnonymousAuthentication() {
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken(
                "anonymous-key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));

        assertThat(AuditActors.currentActor()).isEqualTo("system");
    }

    @Test
    void reportsSystemInsideASystemPermissionScopeEvenWhenAuthenticated() {
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken("alice@acme.com", "n/a", "ROLE_ADMIN"));

        // Seeding runs inside SystemPermissionContext; attributing it to whichever user happened
        // to be on the thread would misreport a background write as a user action.
        String actor = SystemPermissionContext.callAsSystem(AuditActors::currentActor);

        assertThat(actor).isEqualTo("system");
        // The marker is unwound, so the normal resolution resumes afterwards.
        assertThat(AuditActors.currentActor()).isEqualTo("alice@acme.com");
    }
}

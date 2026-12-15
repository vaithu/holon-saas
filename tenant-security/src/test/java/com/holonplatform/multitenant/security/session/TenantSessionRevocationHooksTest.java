package com.holonplatform.multitenant.security.session;

import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.event.TenantStatusChangedEvent;
import com.holonplatform.multitenant.security.audit.IdentityAuditAction;
import com.holonplatform.multitenant.security.audit.IdentityAuditEvent;
import com.holonplatform.multitenant.security.audit.IdentityAuditPublisher;
import com.holonplatform.multitenant.security.testing.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link TenantSessionRevocationHooks}: every hook must revoke the right scope and leave an
 * audit trail, and must not publish an entry when nothing was actually revoked.
 */
class TenantSessionRevocationHooksTest {

    private MutableClock clock;
    private InMemoryTenantSessionRegistry registry;
    private List<IdentityAuditEvent> published;
    private TenantSessionRevocationHooks hooks;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-03-01T10:00:00Z"));
        registry = new InMemoryTenantSessionRegistry(clock,
                new TenantSessionPolicy(Duration.ofMinutes(30), Duration.ofHours(12), 10));
        published = new ArrayList<>();
        IdentityAuditPublisher publisher = published::add;
        hooks = new TenantSessionRevocationHooks(registry, publisher);
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    private void register(String sessionId, String tenantId, String userId) {
        registry.register(TenantSession.create(sessionId, tenantId, userId, clock.instant(),
                clock.instant().plus(Duration.ofHours(12)), "10.0.0.1", "test-agent"));
        clock.advance(Duration.ofSeconds(1));
    }

    @Test
    void passwordChangeRevokesEverySessionOfThatUserOnly() {
        register("s1", "acme", "u1");
        register("s2", "acme", "u1");
        register("s3", "acme", "u2");
        register("s4", "other", "u1");

        long revoked = hooks.onPasswordChanged("acme", "u1");

        assertThat(revoked).isEqualTo(2);
        assertThat(registry.isActive("s1")).isFalse();
        assertThat(registry.isActive("s2")).isFalse();
        // Other users and other tenants keep their sessions.
        assertThat(registry.isActive("s3")).isTrue();
        assertThat(registry.isActive("s4")).isTrue();

        assertThat(published).hasSize(1);
        IdentityAuditEvent event = published.get(0);
        assertThat(event.getTenantId()).isEqualTo("acme");
        assertThat(event.getAction()).isEqualTo(IdentityAuditAction.SESSION_REVOKED_FOR_USER);
        assertThat(event.getResourceId()).isEqualTo("u1");
        assertThat(event.getActor()).isEqualTo("system");
    }

    @Test
    void roleChangeRevokesSessionsAndAttributesTheActingUser() {
        register("s1", "acme", "u1");
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken("alice@acme.com", "n/a", "ROLE_ADMIN"));

        long revoked = hooks.onUserRoleChanged("acme", "u1");

        assertThat(revoked).isEqualTo(1);
        assertThat(registry.isActive("s1")).isFalse();
        assertThat(published).singleElement().satisfies(event -> {
            assertThat(event.getAction()).isEqualTo(IdentityAuditAction.SESSION_REVOKED_FOR_USER);
            assertThat(event.getActor()).isEqualTo("alice@acme.com");
        });
    }

    @Test
    void suspendingAUserRevokesTheirSessions() {
        register("s1", "acme", "u1");

        assertThat(hooks.onUserSuspended("acme", "u1")).isEqualTo(1);
        assertThat(registry.isActive("s1")).isFalse();
        assertThat(published).hasSize(1);
        assertThat(published.get(0).getDescription()).contains("suspended");
    }

    @Test
    void suspendingATenantRevokesEverySessionInIt() {
        register("s1", "acme", "u1");
        register("s2", "acme", "u2");
        register("s3", "other", "u1");

        long revoked = hooks.onTenantSuspended("acme");

        assertThat(revoked).isEqualTo(2);
        assertThat(registry.isActive("s1")).isFalse();
        assertThat(registry.isActive("s2")).isFalse();
        assertThat(registry.isActive("s3")).isTrue();
        assertThat(published).hasSize(1);
        assertThat(published.get(0).getAction())
                .isEqualTo(IdentityAuditAction.SESSION_REVOKED_FOR_TENANT);
    }

    @Test
    void noAuditEntryIsWrittenWhenNothingWasRevoked() {
        // Fail-open auditing would let an attacker flood the audit log by replaying hooks for
        // users with no sessions, so nothing is published when the count is zero.
        assertThat(hooks.onPasswordChanged("acme", "ghost")).isZero();
        assertThat(hooks.onTenantSuspended("empty")).isZero();
        assertThat(hooks.revokeSession("acme", "unknown-session")).isFalse();
        assertThat(published).isEmpty();
    }

    @Test
    void singleSessionRevocationIsAudited() {
        register("s1", "acme", "u1");

        assertThat(hooks.revokeSession("acme", "s1")).isTrue();
        assertThat(registry.isActive("s1")).isFalse();
        assertThat(published).singleElement().satisfies(event -> {
            assertThat(event.getAction()).isEqualTo(IdentityAuditAction.SESSION_REVOKED);
            assertThat(event.getResourceId()).isEqualTo("s1");
        });
    }

    @Test
    void transitionsAwayFromActiveRevokeTheTenantButReactivationDoesNot() {
        register("s1", "acme", "u1");

        // Suspension is the interesting case: every live session must die immediately.
        hooks.onTenantStatusChanged(new TenantStatusChangedEvent(this, "acme",
                TenantStatus.ACTIVE, TenantStatus.SUSPENDED));
        assertThat(registry.isActive("s1")).isFalse();
        assertThat(published).hasSize(1);

        // A new session after reactivation must survive the ACTIVE -> ACTIVE notification.
        register("s2", "acme", "u1");
        hooks.onTenantStatusChanged(new TenantStatusChangedEvent(this, "acme",
                TenantStatus.SUSPENDED, TenantStatus.ACTIVE));
        assertThat(registry.isActive("s2")).isTrue();
        assertThat(published).hasSize(1);
    }

    @Test
    void hooksRejectNullArguments() {
        assertThatThrownBy(() -> hooks.onPasswordChanged("acme", null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> hooks.revokeSession(null, "s1"))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void hooksSurviveAMissingAuditPublisher() {
        TenantSessionRevocationHooks noAudit = new TenantSessionRevocationHooks(registry, null);
        register("s1", "acme", "u1");

        // Revocation must still work when auditing is not wired; only the audit entry is skipped.
        assertThat(noAudit.onPasswordChanged("acme", "u1")).isEqualTo(1);
        assertThat(registry.isActive("s1")).isFalse();
    }
}

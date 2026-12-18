package com.holonplatform.multitenant.security.session;

import com.holonplatform.multitenant.permissions.audit.TenantAccessChangeEvent;
import com.holonplatform.multitenant.permissions.audit.TenantAccessChangeType;
import com.holonplatform.multitenant.security.audit.IdentityAuditAction;
import com.holonplatform.multitenant.security.audit.IdentityAuditEvent;
import com.holonplatform.multitenant.security.testing.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link TenantAccessChangeSessionRevocationListener}: membership-change events must revoke
 * the affected user's sessions and unrelated access-change events must leave sessions untouched.
 */
class TenantAccessChangeSessionRevocationListenerTest {

    private static final String TENANT = "acme";

    private MutableClock clock;
    private InMemoryTenantSessionRegistry registry;
    private List<IdentityAuditEvent> published;
    private TenantAccessChangeSessionRevocationListener listener;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-03-01T10:00:00Z"));
        registry = new InMemoryTenantSessionRegistry(clock,
                new TenantSessionPolicy(Duration.ofMinutes(30), Duration.ofHours(12), 10));
        published = new ArrayList<>();
        TenantSessionRevocationHooks hooks = new TenantSessionRevocationHooks(registry, published::add);
        listener = new TenantAccessChangeSessionRevocationListener(hooks);
    }

    private void register(String sessionId, String tenantId, String userId) {
        registry.register(TenantSession.create(sessionId, tenantId, userId, clock.instant(),
                clock.instant().plus(Duration.ofHours(12)), "10.0.0.1", "test-agent"));
    }

    private TenantAccessChangeEvent event(TenantAccessChangeType type, String subject) {
        return new TenantAccessChangeEvent(this, TENANT, type, subject, "test", "admin@acme.com");
    }

    @Test
    @DisplayName("USER_SUSPENDED revokes that user's sessions only")
    void suspendedEventRevokesUserSessions() {
        register("s1", TENANT, "u1");
        register("s2", TENANT, "u2");
        register("s3", "other", "u1");

        listener.onTenantAccessChanged(event(TenantAccessChangeType.USER_SUSPENDED, "u1"));

        assertThat(registry.isActive("s1")).isFalse();
        assertThat(registry.isActive("s2")).isTrue();
        assertThat(registry.isActive("s3")).isTrue();
        assertThat(published).singleElement().satisfies(audit -> {
            assertThat(audit.getAction()).isEqualTo(IdentityAuditAction.SESSION_REVOKED_FOR_USER);
            assertThat(audit.getResourceId()).isEqualTo("u1");
        });
    }

    @Test
    @DisplayName("USER_REMOVED revokes that user's sessions")
    void removedEventRevokesUserSessions() {
        register("s1", TENANT, "u1");

        listener.onTenantAccessChanged(event(TenantAccessChangeType.USER_REMOVED, "u1"));

        assertThat(registry.isActive("s1")).isFalse();
        assertThat(published).hasSize(1);
    }

    @Test
    @DisplayName("USER_ROLE_CHANGED revokes that user's sessions")
    void roleChangedEventRevokesUserSessions() {
        register("s1", TENANT, "u1");
        register("s2", TENANT, "u2");

        listener.onTenantAccessChanged(event(TenantAccessChangeType.USER_ROLE_CHANGED, "u1"));

        assertThat(registry.isActive("s1")).isFalse();
        assertThat(registry.isActive("s2")).isTrue();
        assertThat(published).singleElement().satisfies(audit -> {
            assertThat(audit.getDescription()).contains("role change");
            assertThat(audit.getResourceId()).isEqualTo("u1");
        });
    }

    @Test
    @DisplayName("unrelated event types do not revoke sessions")
    void unrelatedEventsDoNothing() {
        register("s1", TENANT, "u1");

        for (TenantAccessChangeType type : List.of(
                TenantAccessChangeType.PERMISSIONS_SET,
                TenantAccessChangeType.PERMISSIONS_GRANTED,
                TenantAccessChangeType.PERMISSIONS_REVOKED,
                TenantAccessChangeType.PERMISSIONS_CLEARED,
                TenantAccessChangeType.DEFAULT_PERMISSIONS_SEEDED,
                TenantAccessChangeType.ROLE_CREATED,
                TenantAccessChangeType.ROLE_DELETED,
                TenantAccessChangeType.ROLE_OVERRIDE_CHANGED,
                TenantAccessChangeType.ROLE_VIEW_RESET,
                TenantAccessChangeType.ROLE_RESET,
                TenantAccessChangeType.USER_ADDED,
                TenantAccessChangeType.USER_ACTIVATED)) {
            listener.onTenantAccessChanged(event(type, "u1"));
        }

        assertThat(registry.isActive("s1")).isTrue();
        assertThat(published).isEmpty();
    }

    @Test
    @DisplayName("a user-scoped event without a subject is ignored safely")
    void missingSubjectIsIgnored() {
        register("s1", TENANT, "u1");

        listener.onTenantAccessChanged(event(TenantAccessChangeType.USER_SUSPENDED, null));
        listener.onTenantAccessChanged(event(TenantAccessChangeType.USER_SUSPENDED, " "));

        assertThat(registry.isActive("s1")).isTrue();
        assertThat(published).isEmpty();
    }
}

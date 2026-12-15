package com.holonplatform.multitenant.security.session;

import com.holonplatform.multitenant.security.testing.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link InMemoryTenantSessionRegistry}.
 */
class InMemoryTenantSessionRegistryTest {

    private MutableClock clock;
    private InMemoryTenantSessionRegistry registry;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        registry = new InMemoryTenantSessionRegistry(clock,
                new TenantSessionPolicy(Duration.ofMinutes(10), Duration.ofHours(1), 2));
    }

    private TenantSession session(String id, String tenant, String user) {
        return TenantSession.create(id, tenant, user, clock.instant(),
                registry.getPolicy().absoluteExpiryFor(clock.instant()), "10.0.0.1", "test-agent");
    }

    @Test
    void registerStoresActiveSessionWithAbsoluteExpiry() {
        TenantSession stored = registry.register(session("s1", "acme", "u1"));

        assertThat(stored.expiresAt()).isEqualTo(clock.instant().plus(Duration.ofHours(1)));
        assertThat(registry.isActive("s1")).isTrue();
        assertThat(registry.find("s1")).isPresent();
        assertThat(registry.isActive("missing")).isFalse();
    }

    @Test
    void concurrentSessionLimitRevokesOldestSessions() {
        registry.register(session("s1", "acme", "u1"));
        clock.advance(Duration.ofSeconds(1));
        registry.register(session("s2", "acme", "u1"));
        clock.advance(Duration.ofSeconds(1));
        registry.register(session("s3", "acme", "u1"));

        assertThat(registry.isActive("s1")).isFalse();
        assertThat(registry.isActive("s2")).isTrue();
        assertThat(registry.isActive("s3")).isTrue();
        assertThat(registry.findActiveByUser("acme", "u1")).hasSize(2);
    }

    @Test
    void idleTimeoutExpiresSessionAndTouchExtendsIt() {
        registry.register(session("s1", "acme", "u1"));
        clock.advance(Duration.ofMinutes(5));
        Instant touchedAt = clock.instant();
        assertThat(registry.touch("s1", touchedAt)).isTrue();

        clock.advance(Duration.ofMinutes(8));
        assertThat(registry.isActive("s1")).isTrue();
        assertThat(registry.find("s1").orElseThrow().lastAccessedAt()).isEqualTo(touchedAt);

        clock.advance(Duration.ofMinutes(3));
        assertThat(registry.isActive("s1")).isFalse();
    }

    @Test
    void absoluteExpiryIsEnforcedEvenWhenActive() {
        TenantSession shortLived = TenantSession.create("s1", "acme", "u1", clock.instant(),
                clock.instant().plus(Duration.ofMinutes(2)), null, null);
        registry.register(shortLived);
        assertThat(registry.isActive("s1")).isTrue();

        clock.advance(Duration.ofMinutes(3));
        assertThat(registry.isActive("s1")).isFalse();
    }

    @Test
    void revokeIsIdempotentAndScoped() {
        registry.register(session("s1", "acme", "u1"));
        clock.advance(Duration.ofSeconds(1));
        registry.register(session("s2", "acme", "u1"));
        registry.register(session("s3", "acme", "u2"));
        registry.register(session("s4", "other", "u1"));

        assertThat(registry.revoke("s1")).isTrue();
        assertThat(registry.revoke("s1")).isFalse();
        assertThat(registry.isActive("s1")).isFalse();

        assertThat(registry.revokeAllForUser("acme", "u1")).isEqualTo(1);
        assertThat(registry.isActive("s2")).isFalse();
        assertThat(registry.isActive("s3")).isTrue();
        assertThat(registry.isActive("s4")).isTrue();

        assertThat(registry.revokeAllForTenant("acme")).isEqualTo(1);
        assertThat(registry.isActive("s3")).isFalse();
        assertThat(registry.isActive("s4")).isTrue();
    }
}

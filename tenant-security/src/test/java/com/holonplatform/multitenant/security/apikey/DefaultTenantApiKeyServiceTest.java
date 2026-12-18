package com.holonplatform.multitenant.security.apikey;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.exception.TenantMismatchException;
import com.holonplatform.multitenant.security.audit.IdentityAuditAction;
import com.holonplatform.multitenant.security.audit.IdentityAuditEvent;
import com.holonplatform.multitenant.security.testing.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link DefaultTenantApiKeyService} against the in-memory store.
 */
class DefaultTenantApiKeyServiceTest {

    private static final String TENANT = "acme";

    private MutableClock clock;
    private InMemoryTenantApiKeyStore store;
    private List<IdentityAuditEvent> auditEvents;
    private DefaultTenantApiKeyService service;

    @BeforeEach
    void setUp() {
        // Key management is tenant-scoped and refuses a caller-supplied tenant id when nothing is
        // bound, so the default state is the tenant the test manages keys for.
        TenantContext.set(TenantDetails.builder(TENANT).build());
        clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        store = new InMemoryTenantApiKeyStore();
        auditEvents = new ArrayList<>();
        service = new DefaultTenantApiKeyService(store, clock, auditEvents::add);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void createStoresHashOnlyAndAuthenticatesWithOriginalSecret() {
        ApiKeyCreated created = service.create(TENANT, "Reporting bot", "reporting-bot",
                Set.of("REPORTS_READ", "customer-details:READ"), null);

        ApiKeyToken.Parsed parsed = ApiKeyToken.parse(created.token()).orElseThrow();
        assertThat(parsed.tenantId()).isEqualTo(TENANT);
        assertThat(parsed.prefix()).isEqualTo(created.prefix());

        TenantApiKey stored = store.findByPrefix(TENANT, created.prefix()).orElseThrow();
        assertThat(stored.getSecretHash()).isEqualTo(ApiKeyToken.hashSecret(parsed.secret()));
        assertThat(stored.getSecretHash()).isNotEqualTo(parsed.secret());
        assertThat(stored.scopeSet()).containsExactlyInAnyOrder("REPORTS_READ", "customer-details:READ");
        assertThat(stored.getCreatedBy()).isEqualTo("system");

        Optional<TenantApiKey> authenticated = service.authenticate(
                TENANT, parsed.prefix(), parsed.secret(), clock.instant());
        assertThat(authenticated).isPresent();
        assertThat(authenticated.get().getName()).isEqualTo("Reporting bot");
        assertThat(authenticated.get().getServiceAccount()).isEqualTo("reporting-bot");
    }

    @Test
    void authenticateFailsClosedForWrongSecretWrongPrefixAndExpiry() {
        ApiKeyCreated created = service.create(TENANT, "Key", null, Set.of("A"),
                clock.instant().plusSeconds(60));
        ApiKeyToken.Parsed parsed = ApiKeyToken.parse(created.token()).orElseThrow();

        assertThat(service.authenticate(TENANT, parsed.prefix(), "wrong-secret-value-000000000000", clock.instant()))
                .isEmpty();
        assertThat(service.authenticate(TENANT, "hsk_00000000", parsed.secret(), clock.instant()))
                .isEmpty();
        assertThat(service.authenticate("other", parsed.prefix(), parsed.secret(), clock.instant()))
                .isEmpty();

        clock.advance(Duration.ofSeconds(61));
        assertThat(service.authenticate(TENANT, parsed.prefix(), parsed.secret(), clock.instant())).isEmpty();
    }

    @Test
    void revokeInvalidatesKeyAndPublishesAudit() {
        ApiKeyCreated created = service.create(TENANT, "Key", null, Set.of("A"), null);
        ApiKeyToken.Parsed parsed = ApiKeyToken.parse(created.token()).orElseThrow();

        assertThat(service.revoke(TENANT, created.prefix())).isTrue();
        assertThat(service.revoke(TENANT, created.prefix())).isFalse();
        assertThat(service.authenticate(TENANT, parsed.prefix(), parsed.secret(), clock.instant())).isEmpty();

        assertThat(auditEvents)
                .extracting(IdentityAuditEvent::getAction)
                .contains(IdentityAuditAction.API_KEY_CREATED, IdentityAuditAction.API_KEY_REVOKED);
        IdentityAuditEvent revoked = auditEvents.stream()
                .filter(e -> e.getAction() == IdentityAuditAction.API_KEY_REVOKED)
                .findFirst().orElseThrow();
        assertThat(revoked.getResourceId()).isEqualTo(created.prefix());
        assertThat(revoked.getActor()).isEqualTo("system");
    }

    @Test
    void rotateInvalidatesOldTokenAndKeepsSingleLiveKey() {
        ApiKeyCreated created = service.create(TENANT, "Key", null, Set.of("A"), null);
        ApiKeyToken.Parsed oldParsed = ApiKeyToken.parse(created.token()).orElseThrow();
        String oldPrefix = created.prefix();

        ApiKeyCreated rotated = service.rotate(TENANT, oldPrefix);
        ApiKeyToken.Parsed newParsed = ApiKeyToken.parse(rotated.token()).orElseThrow();

        assertThat(rotated.prefix()).isNotEqualTo(oldPrefix);
        assertThat(newParsed.prefix()).isEqualTo(rotated.prefix());
        assertThat(service.authenticate(TENANT, oldParsed.prefix(), oldParsed.secret(), clock.instant()))
                .isEmpty();
        assertThat(service.authenticate(TENANT, newParsed.prefix(), newParsed.secret(), clock.instant()))
                .isPresent();
        assertThat(service.list(TENANT)).hasSize(1);
        assertThat(service.list(TENANT).get(0).getPrefix()).isEqualTo(rotated.prefix());
        assertThat(auditEvents)
                .extracting(IdentityAuditEvent::getAction)
                .contains(IdentityAuditAction.API_KEY_ROTATED);
    }

    @Test
    void rotatingRevokedKeyIsRejected() {
        ApiKeyCreated created = service.create(TENANT, "Key", null, Set.of("A"), null);
        service.revoke(TENANT, created.prefix());

        assertThatThrownBy(() -> service.rotate(TENANT, created.prefix()))
                .isInstanceOf(com.holonplatform.multitenant.security.TenantSecurityException.class);
    }

    @Test
    void touchLastUsedRecordsTimestamp() {
        ApiKeyCreated created = service.create(TENANT, "Key", null, Set.of("A"), null);
        clock.advance(Duration.ofMinutes(5));

        assertThat(service.touchLastUsed(TENANT, created.prefix())).isTrue();
        assertThat(service.find(TENANT, created.prefix()).orElseThrow().getLastUsedAt())
                .isEqualTo(clock.instant());
    }

    @Test
    void rejectsInvalidScopeNameExpiryAndName() {
        assertThatThrownBy(() -> service.create(TENANT, " ", null, Set.of("A"), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.create(TENANT, "Key", null, Set.of("A,B"), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.create(TENANT, "Key", null, Set.of(" "), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.create(TENANT, "Key", null, Set.of("A"),
                clock.instant().minusSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void operationsRejectCrossTenantAddressingWhenTenantContextBound() {
        TenantContext.set(TenantDetails.builder("other").build());

        assertThatThrownBy(() -> service.create(TENANT, "Key", null, Set.of("A"), null))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.list(TENANT))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.revoke(TENANT, "hsk_00000000"))
                .isInstanceOf(TenantMismatchException.class);
    }
}

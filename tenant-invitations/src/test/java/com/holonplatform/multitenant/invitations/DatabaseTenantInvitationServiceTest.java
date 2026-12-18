package com.holonplatform.multitenant.invitations;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.invitations.exception.InvitationAlreadyAcceptedException;
import com.holonplatform.multitenant.invitations.exception.InvitationException;
import com.holonplatform.multitenant.invitations.exception.InvitationExpiredException;
import com.holonplatform.multitenant.invitations.InvitationTokens;
import com.holonplatform.multitenant.invitations.exception.InvitationNotFoundException;
import com.holonplatform.multitenant.invitations.internal.DatabaseTenantInvitationService;
import com.holonplatform.multitenant.invitations.internal.UserInvitationDatastoreHelper;
import com.holonplatform.multitenant.permissions.audit.TenantAccessChangeEvent;
import com.holonplatform.multitenant.permissions.audit.TenantAccessChangeType;
import com.holonplatform.multitenant.users.TenantRole;
import com.holonplatform.multitenant.users.TenantUser;
import com.holonplatform.multitenant.users.TenantUserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests for {@link DatabaseTenantInvitationService}.
 *
 * <p>The {@link UserInvitationDatastoreHelper} dependency is a Mockito mock backed by an
 * in-memory {@link ConcurrentHashMap}, so all queries behave like a real database without
 * requiring one. This preserves the business-behavior test cases that were previously
 * exercised against the in-memory {@code DefaultTenantInvitationService}.
 */
class DatabaseTenantInvitationServiceTest {

    /**
     * Invitations are tenant-scoped: the service refuses a caller-supplied tenant id when nothing
     * is bound to the thread, so a test starts with the tenant it acts on. The two tests that
     * deliberately drive two workspaces from one thread clear this and declare platform scope.
     */
    @BeforeEach
    void bindTenant() {
        TenantContext.set(TenantDetails.builder("acme").build());
    }

    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    private Map<String, UserInvitation> store;
    private UserInvitationDatastoreHelper datastoreHelper;
    private TenantUserService tenantUserService;
    private ApplicationEventPublisher eventPublisher;
    private InvitationSender invitationSender;
    private DatabaseTenantInvitationService service;

    @BeforeEach
    void setUp() {
        store = new ConcurrentHashMap<>();
        datastoreHelper = mock(UserInvitationDatastoreHelper.class);

        when(datastoreHelper.save(any(UserInvitation.class))).thenAnswer(inv -> {
            UserInvitation invitation = inv.getArgument(0);
            store.put(invitation.token(), invitation);
            return invitation;
        });
        when(datastoreHelper.findByToken(anyString())).thenAnswer(inv ->
                Optional.ofNullable(store.get(inv.getArgument(0, String.class))));
        when(datastoreHelper.findByTenantIdAndStatus(anyString(), any(InvitationStatus.class))).thenAnswer(inv -> {
            String tenantId = inv.getArgument(0, String.class);
            InvitationStatus status = inv.getArgument(1, InvitationStatus.class);
            List<UserInvitation> result = new ArrayList<>(store.values().stream()
                    .filter(i -> i.tenantId().equals(tenantId) && i.status() == status)
                    .sorted((a, b) -> b.createdAt().compareTo(a.createdAt()))
                    .toList());
            return result;
        });
        when(datastoreHelper.findByTenantIdAndEmail(anyString(), anyString())).thenAnswer(inv -> {
            String tenantId = inv.getArgument(0, String.class);
            String email = inv.getArgument(1, String.class);
            return store.values().stream()
                    .filter(i -> i.tenantId().equals(tenantId) && i.email().equalsIgnoreCase(email))
                    .sorted((a, b) -> b.createdAt().compareTo(a.createdAt()))
                    .toList();
        });
        when(datastoreHelper.findPendingByTenantIdAndEmail(anyString(), anyString())).thenAnswer(inv -> {
            String tenantId = inv.getArgument(0, String.class);
            String email = inv.getArgument(1, String.class);
            return store.values().stream()
                    .filter(i -> i.tenantId().equals(tenantId) && i.email().equalsIgnoreCase(email)
                            && i.status() == InvitationStatus.PENDING)
                    .findFirst();
        });
        when(datastoreHelper.findAllExpiredPending(any(Instant.class))).thenAnswer(inv -> {
            Instant now = inv.getArgument(0, Instant.class);
            return store.values().stream()
                    .filter(i -> i.status() == InvitationStatus.PENDING && i.expiresAt().isBefore(now))
                    .toList();
        });
        when(datastoreHelper.deleteByToken(anyString())).thenAnswer(inv -> {
            String tokenHash = inv.getArgument(0, String.class);
            return store.remove(tokenHash) != null ? 1L : 0L;
        });
        when(datastoreHelper.deleteByTenantId(anyString())).thenAnswer(inv -> {
            String tenantId = inv.getArgument(0, String.class);
            List<String> toRemove = store.values().stream()
                    .filter(i -> i.tenantId().equals(tenantId))
                    .map(UserInvitation::token)
                    .toList();
            toRemove.forEach(store::remove);
            return (long) toRemove.size();
        });

        tenantUserService = mock(TenantUserService.class);
        when(tenantUserService.findByEmail(anyString(), anyString())).thenReturn(Optional.empty());
        when(tenantUserService.acceptInvitation(anyString(), anyString(), anyString(), any(TenantRole.class), any()))
                .thenAnswer(inv -> TenantUser.builder(inv.getArgument(1), inv.getArgument(0), inv.getArgument(2))
                        .role(inv.getArgument(3)).build());

        eventPublisher = mock(ApplicationEventPublisher.class);
        invitationSender = mock(InvitationSender.class);

        service = new DatabaseTenantInvitationService(
                datastoreHelper, tenantUserService, eventPublisher, invitationSender,
                "https://app.example.com/accept-invite");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    /** Collects every {@link TenantAccessChangeEvent} published so far, ignoring other events. */
    private List<TenantAccessChangeEvent> accessEvents() {
        ArgumentCaptor<ApplicationEvent> captor = ArgumentCaptor.forClass(ApplicationEvent.class);
        verify(eventPublisher, atLeast(0)).publishEvent(captor.capture());
        return captor.getAllValues().stream()
                .filter(TenantAccessChangeEvent.class::isInstance)
                .map(TenantAccessChangeEvent.class::cast)
                .toList();
    }

    // ── invite() ──────────────────────────────────────────────────────────────

    @Test
    @DisplayName("invite creates a PENDING invitation and sends an email")
    void invite_createsPendingInvitation_andSendsEmail() {
        InvitationRequest request = InvitationRequest.builder("acme", "user@example.com")
                .invitedByUserId("admin-1").platformRole(TenantRole.MEMBER).build();

        UserInvitation result = service.invite(request);

        assertThat(result.status()).isEqualTo(InvitationStatus.PENDING);
        assertThat(result.tenantId()).isEqualTo("acme");
        assertThat(result.email()).isEqualTo("user@example.com");
        assertThat(service.findByToken(result.token())).contains(result);
        verify(invitationSender, times(1)).send(any(UserInvitation.class), anyString());
    }

    @Test
    @DisplayName("invite works fine when no InvitationSender bean is configured")
    void invite_withoutSender_stillCreatesInvitation() {
        service = new DatabaseTenantInvitationService(
                datastoreHelper, tenantUserService, eventPublisher, null,
                "https://app.example.com/accept-invite");

        UserInvitation result = service.invite(
                InvitationRequest.builder("acme", "user@example.com").build());

        assertThat(result.status()).isEqualTo(InvitationStatus.PENDING);
    }

    @Test
    @DisplayName("invite rejects invalid email addresses")
    void invite_rejectsInvalidEmail() {
        assertThatThrownBy(() -> service.invite(InvitationRequest.builder("acme", "not-an-email").build()))
                .isInstanceOf(InvitationException.class);
    }

    @Test
    @DisplayName("invite throws when a pending invitation already exists for the email")
    void invite_duplicatePending_throws() {
        service.invite(InvitationRequest.builder("acme", "user@example.com").build());

        assertThatThrownBy(() -> service.invite(InvitationRequest.builder("acme", "user@example.com").build()))
                .isInstanceOf(InvitationException.class);
    }

    @Test
    @DisplayName("invite succeeds again after the prior invitation was revoked")
    void invite_afterRevoke_succeeds() {
        UserInvitation first = service.invite(InvitationRequest.builder("acme", "user@example.com").build());
        service.revoke("acme", first.token());

        UserInvitation second = service.invite(InvitationRequest.builder("acme", "user@example.com").build());

        assertThat(second.status()).isEqualTo(InvitationStatus.PENDING);
    }

    @Test
    @DisplayName("invite succeeds again after the prior invitation was accepted")
    void invite_afterAccept_succeeds() {
        UserInvitation first = service.invite(InvitationRequest.builder("acme", "user@example.com").build());
        service.accept(first.token(), "S3cret!");

        UserInvitation second = service.invite(InvitationRequest.builder("acme", "user@example.com").build());

        assertThat(second.status()).isEqualTo(InvitationStatus.PENDING);
    }

    @Test
    @DisplayName("invite throws NullPointerException for a null request")
    void invite_null_throwsNpe() {
        assertThatThrownBy(() -> service.invite(null)).isInstanceOf(NullPointerException.class);
    }

    // ── accept() ──────────────────────────────────────────────────────────────

    @Test
    @DisplayName("accept creates and activates a TenantUser and publishes InvitationAcceptedEvent")
    void accept_createsAndActivatesUser_andPublishesEvent() {
        UserInvitation invitation = service.invite(
                InvitationRequest.builder("acme", "user@example.com").platformRole(TenantRole.ADMIN).build());

        TenantUser activeUser = service.accept(invitation.token(), "S3cret!");

        assertThat(activeUser).isNotNull();
        assertThat(activeUser.getTenantId()).isEqualTo("acme");
        assertThat(activeUser.getEmail()).isEqualTo("user@example.com");
        assertThat(service.findByToken(invitation.token())).get()
                .extracting(UserInvitation::status).isEqualTo(InvitationStatus.ACCEPTED);

        verify(eventPublisher, times(1)).publishEvent(any(InvitationAcceptedEvent.class));
    }

    @Test
    @DisplayName("accept passes the raw password through the InvitationAcceptedEvent")
    void accept_passesRawPasswordInEvent() {
        UserInvitation invitation = service.invite(
                InvitationRequest.builder("acme", "user@example.com").build());

        service.accept(invitation.token(), "Sup3rSecret!");

        ArgumentCaptor<ApplicationEvent> captor = ArgumentCaptor.forClass(ApplicationEvent.class);
        verify(eventPublisher, atLeastOnce()).publishEvent(captor.capture());
        InvitationAcceptedEvent accepted = captor.getAllValues().stream()
                .filter(InvitationAcceptedEvent.class::isInstance)
                .map(InvitationAcceptedEvent.class::cast)
                .findFirst()
                .orElseThrow();
        assertThat(accepted.getRawPassword()).isEqualTo("Sup3rSecret!");
    }

    @Test
    @DisplayName("accept throws InvitationNotFoundException for an unknown token")
    void accept_unknownToken_throwsNotFound() {
        assertThatThrownBy(() -> service.accept("unknown-token", "pwd"))
                .isInstanceOf(InvitationNotFoundException.class);
    }

    @Test
    @DisplayName("accept throws InvitationExpiredException and marks the invitation EXPIRED")
    void accept_expiredInvitation_throwsExpired_andMarksExpired() {
        UserInvitation invitation = service.invite(
                InvitationRequest.builder("acme", "user@example.com").build());
        expireNow(invitation);

        assertThatThrownBy(() -> service.accept(invitation.token(), "pwd"))
                .isInstanceOf(InvitationExpiredException.class);

        assertThat(service.findByToken(invitation.token())).get()
                .extracting(UserInvitation::status).isEqualTo(InvitationStatus.EXPIRED);
    }

    @Test
    @DisplayName("accept throws InvitationAlreadyAcceptedException when already accepted")
    void accept_alreadyAccepted_throws() {
        UserInvitation invitation = service.invite(
                InvitationRequest.builder("acme", "user@example.com").build());
        service.accept(invitation.token(), "pwd1");

        assertThatThrownBy(() -> service.accept(invitation.token(), "pwd2"))
                .isInstanceOf(InvitationAlreadyAcceptedException.class);
    }

    @Test
    @DisplayName("accept throws InvitationAlreadyAcceptedException when revoked")
    void accept_revoked_throwsAlreadyAccepted() {
        UserInvitation invitation = service.invite(
                InvitationRequest.builder("acme", "user@example.com").build());
        service.revoke("acme", invitation.token());

        assertThatThrownBy(() -> service.accept(invitation.token(), "pwd"))
                .isInstanceOf(InvitationAlreadyAcceptedException.class);
    }

    @Test
    @DisplayName("accept throws NullPointerException for a null token")
    void accept_nullToken_throwsNpe() {
        assertThatThrownBy(() -> service.accept(null, "pwd")).isInstanceOf(NullPointerException.class);
    }

    // ── revoke() ──────────────────────────────────────────────────────────────

    @Test
    @DisplayName("revoke changes a pending invitation's status to REVOKED")
    void revoke_pending_changesStatus() {
        UserInvitation invitation = service.invite(
                InvitationRequest.builder("acme", "user@example.com").build());

        service.revoke("acme", invitation.token());

        assertThat(service.findByToken(invitation.token())).get()
                .extracting(UserInvitation::status).isEqualTo(InvitationStatus.REVOKED);
    }

    @Test
    @DisplayName("revoke is a silent no-op for a token belonging to another tenant")
    void revoke_wrongTenant_noOp() {
        UserInvitation invitation = service.invite(
                InvitationRequest.builder("acme", "user@example.com").build());

        // Bind the tenant the caller claims to act for, so the tenant guard passes and it is the
        // service's own "this token is not ours" check that makes the call a no-op.
        TenantContext.set(TenantDetails.builder("other-tenant").build());
        service.revoke("other-tenant", invitation.token());

        assertThat(service.findByToken(invitation.token())).get()
                .extracting(UserInvitation::status).isEqualTo(InvitationStatus.PENDING);
    }

    @Test
    @DisplayName("revoke is a silent no-op when already accepted")
    void revoke_alreadyAccepted_noOp() {
        UserInvitation invitation = service.invite(
                InvitationRequest.builder("acme", "user@example.com").build());
        service.accept(invitation.token(), "pwd");

        service.revoke("acme", invitation.token());

        assertThat(service.findByToken(invitation.token())).get()
                .extracting(UserInvitation::status).isEqualTo(InvitationStatus.ACCEPTED);
    }

    @Test
    @DisplayName("revoke is a silent no-op for an unknown token")
    void revoke_unknownToken_noOp() {
        service.revoke("acme", "unknown-token");
        // no exception thrown
    }

    // ── findPendingByTenant() / findByEmail() ────────────────────────────────

    @Test
    @DisplayName("findPendingByTenant returns only PENDING invitations, newest first")
    void findPendingByTenant_returnsOnlyPending_newestFirst() throws InterruptedException {
        UserInvitation first = service.invite(
                InvitationRequest.builder("acme", "user1@example.com").build());
        Thread.sleep(5);
        UserInvitation second = service.invite(
                InvitationRequest.builder("acme", "user2@example.com").build());
        service.accept(first.token(), "pwd");

        List<UserInvitation> pending = service.findPendingByTenant("acme");

        assertThat(pending).extracting(UserInvitation::tokenHash).containsExactly(second.tokenHash());
    }

    @Test
    @DisplayName("findByEmail returns invitations for the email regardless of status, case-insensitively")
    void findByEmail_returnsAllStatuses_caseInsensitive() {
        UserInvitation invitation = service.invite(
                InvitationRequest.builder("acme", "User@Example.com").build());
        service.revoke("acme", invitation.token());

        List<UserInvitation> found = service.findByEmail("acme", "user@example.com");

        assertThat(found).extracting(UserInvitation::tokenHash).containsExactly(invitation.tokenHash());
    }

    @Test
    @DisplayName("findPendingByTenant and findByEmail respect tenant isolation")
    void queries_respectTenantIsolation() {
        // Two workspaces driven from one thread with no tenant of its own — exactly what platform
        // scope declares, and what the tenant guard now requires to be declared.
        TenantContext.clear();
        TenantContext.runInPlatformScope(() -> {
            service.invite(InvitationRequest.builder("acme", "user@example.com").build());
            service.invite(InvitationRequest.builder("globex", "user@example.com").build());

            assertThat(service.findPendingByTenant("acme")).hasSize(1);
            assertThat(service.findPendingByTenant("globex")).hasSize(1);
        });
    }

    // ── cleanupExpired() ──────────────────────────────────────────────────────

    @Test
    @DisplayName("cleanupExpired marks expired PENDING invitations as EXPIRED and returns the count")
    void cleanupExpired_marksExpiredPending_returnsCount() {
        UserInvitation expired = service.invite(
                InvitationRequest.builder("acme", "expired@example.com").build());
        expireNow(expired);
        UserInvitation stillValid = service.invite(
                InvitationRequest.builder("acme", "valid@example.com").build());
        UserInvitation acceptedOne = service.invite(
                InvitationRequest.builder("acme", "accepted@example.com").build());
        service.accept(acceptedOne.token(), "pwd");
        // Even though its validity window has technically passed, an ACCEPTED
        // invitation must never be reported/mutated by cleanupExpired.
        expireNow(service.findByToken(acceptedOne.token()).orElseThrow());

        int count = service.cleanupExpired();

        assertThat(count).isEqualTo(1);
        assertThat(service.findByToken(expired.token())).get()
                .extracting(UserInvitation::status).isEqualTo(InvitationStatus.EXPIRED);
        assertThat(service.findByToken(stillValid.token())).get()
                .extracting(UserInvitation::status).isEqualTo(InvitationStatus.PENDING);
        assertThat(service.findByToken(acceptedOne.token())).get()
                .extracting(UserInvitation::status).isEqualTo(InvitationStatus.ACCEPTED);
    }

    // ── Test helpers ──────────────────────────────────────────────────────────

    /** Directly rewrites the stored invitation's expiry to a moment in the past, deterministically. */
    private void expireNow(UserInvitation invitation) {
        UserInvitation stored = store.get(invitation.tokenHash());
        stored.setExpiresAt(Instant.now().minusSeconds(60));
        store.put(stored.tokenHash(), stored);
    }

    // ── deleteAll() ───────────────────────────────────────────────────────────

    @Test
    @DisplayName("deleteAll removes only the target tenant's invitations")
    void deleteAll_removesOnlyTargetTenant() {
        TenantContext.clear();
        TenantContext.runInPlatformScope(() -> {
            UserInvitation acmeInv = service.invite(
                    InvitationRequest.builder("acme", "user@example.com").build());
            UserInvitation globexInv = service.invite(
                    InvitationRequest.builder("globex", "user@example.com").build());

            service.deleteAll("acme");

            assertThat(service.findByToken(acmeInv.token())).isEmpty();
            assertThat(service.findByToken(globexInv.token())).isPresent();
            assertThat(service.findByToken(globexInv.token()).get().tokenHash())
                    .isEqualTo(InvitationTokens.hash(globexInv.token()));
        });
    }

    // ── Access-change audit events ────────────────────────────────────────────

    @Test
    @DisplayName("invite publishes INVITATION_CREATED using the email as subject (no user exists yet)")
    void invite_publishesInvitationCreatedEvent() {
        service.invite(InvitationRequest.builder("acme", "user@example.com")
                .platformRole(TenantRole.ADMIN).build());

        assertThat(accessEvents()).singleElement().satisfies(event -> {
            assertThat(event.getTenantId()).isEqualTo("acme");
            assertThat(event.getType()).isEqualTo(TenantAccessChangeType.INVITATION_CREATED);
            assertThat(event.getSubject()).isEqualTo("user@example.com");
            assertThat(event.getActor()).isEqualTo("system");
            assertThat(event.getDetail()).contains("ADMIN");
        });
    }

    @Test
    @DisplayName("invite records the authenticated inviter as the event actor")
    void invite_publishesEventWithAuthenticatedActor() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("admin@example.com", "n/a", List.of()));
        when(tenantUserService.findByEmail("acme", "admin@example.com"))
                .thenReturn(Optional.of(TenantUser.builder("admin-1", "acme", "admin@example.com")
                        .role(TenantRole.ADMIN).status(com.holonplatform.multitenant.users.TenantUserStatus.ACTIVE)
                        .build()));

        service.invite(InvitationRequest.builder("acme", "user@example.com")
                .platformRole(TenantRole.MEMBER).build());

        assertThat(accessEvents()).singleElement()
                .extracting(TenantAccessChangeEvent::getActor).isEqualTo("admin@example.com");
    }

    @Test
    @DisplayName("revoke publishes INVITATION_REVOKED using the invitee email as subject")
    void revoke_publishesInvitationRevokedEvent() {
        UserInvitation invitation = service.invite(
                InvitationRequest.builder("acme", "user@example.com").build());

        service.revoke("acme", invitation.token());

        assertThat(accessEvents()).filteredOn(e ->
                        e.getType() == TenantAccessChangeType.INVITATION_REVOKED)
                .singleElement().satisfies(event -> {
                    assertThat(event.getTenantId()).isEqualTo("acme");
                    assertThat(event.getSubject()).isEqualTo("user@example.com");
                    assertThat(event.getDetail()).contains("revoked");
                });
    }

    @Test
    @DisplayName("revoke of a non-pending invitation publishes nothing")
    void revoke_noOp_doesNotPublish() {
        service.revoke("acme", "unknown-token");

        assertThat(accessEvents()).isEmpty();
    }

    @Test
    @DisplayName("accept publishes INVITATION_ACCEPTED keyed by the invitee email")
    void accept_publishesInvitationAcceptedEvent() {
        UserInvitation invitation = service.invite(
                InvitationRequest.builder("acme", "user@example.com")
                        .platformRole(TenantRole.MEMBER).build());

        service.accept(invitation.token(), "S3cret!");

        // The membership this created is announced by tenantUserService.acceptInvitation(...)
        // as USER_ADDED; this event records only that the invitation was consumed. Emitting
        // USER_ADDED here as well produced two "user added" entries per acceptance.
        assertThat(accessEvents())
                .filteredOn(e -> e.getType() == TenantAccessChangeType.INVITATION_ACCEPTED)
                .singleElement().satisfies(event -> {
                    assertThat(event.getTenantId()).isEqualTo("acme");
                    assertThat(event.getSubject()).isEqualTo("user@example.com");
                    assertThat(event.getDetail()).contains("MEMBER");
                });
    }

    @Test
    @DisplayName("accept publishes its access-change event only after the transaction commits")
    void accept_publishesAccessEventAfterCommitOnly() {
        UserInvitation invitation = service.invite(
                InvitationRequest.builder("acme", "user@example.com").build());
        TransactionSynchronizationManager.initSynchronization();

        service.accept(invitation.token(), "S3cret!");
        // The InvitationAcceptedEvent is published immediately (existing contract); the
        // access-change audit event for the consumed invitation waits for the commit.
        assertThat(accessEvents())
                .filteredOn(e -> e.getType() == TenantAccessChangeType.INVITATION_ACCEPTED)
                .isEmpty();

        List<TransactionSynchronization> syncs =
                TransactionSynchronizationManager.getSynchronizations();
        syncs.forEach(TransactionSynchronization::afterCommit);

        assertThat(accessEvents())
                .filteredOn(e -> e.getType() == TenantAccessChangeType.INVITATION_ACCEPTED)
                .singleElement()
                .extracting(TenantAccessChangeEvent::getSubject)
                .isEqualTo("user@example.com");
    }

    @Test
    @DisplayName("a rolled-back accept publishes no access-change event")
    void accept_rollback_doesNotPublishAccessEvent() {
        UserInvitation invitation = service.invite(
                InvitationRequest.builder("acme", "user@example.com").build());
        TransactionSynchronizationManager.initSynchronization();

        service.accept(invitation.token(), "S3cret!");
        List<TransactionSynchronization> syncs =
                TransactionSynchronizationManager.getSynchronizations();
        syncs.forEach(sync ->
                sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        // The invite-time event (published before the transaction) is unaffected; the
        // accept-time event must not be published when the transaction rolls back.
        assertThat(accessEvents())
                .filteredOn(e -> e.getType() == TenantAccessChangeType.INVITATION_ACCEPTED)
                .isEmpty();
    }
}

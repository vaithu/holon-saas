package com.holonplatform.multitenant.invitations;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.exception.TenantMismatchException;
import com.holonplatform.multitenant.invitations.exception.InvitationAlreadyAcceptedException;
import com.holonplatform.multitenant.invitations.exception.InvitationException;
import com.holonplatform.multitenant.invitations.internal.DatabaseTenantInvitationService;
import com.holonplatform.multitenant.invitations.internal.UserInvitationDatastoreHelper;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;
import com.holonplatform.multitenant.users.TenantRole;
import com.holonplatform.multitenant.users.TenantUser;
import com.holonplatform.multitenant.users.TenantUserService;
import com.holonplatform.multitenant.users.TenantUserStatus;
import jakarta.persistence.OptimisticLockException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DatabaseTenantInvitationSecurityTest {

    private static final String TENANT = "acme";

    /**
     * Invitations are tenant-scoped: the service refuses a caller-supplied tenant id when nothing
     * is bound, so a test starts with the tenant it acts on. The mismatch test binds another one.
     */
    @BeforeEach
    void bindTenant() {
        TenantContext.set(TenantDetails.builder(TENANT).build());
    }

    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    private final Map<String, UserInvitation> store = new ConcurrentHashMap<>();
    private final AtomicBoolean failNextAcceptedSave = new AtomicBoolean(false);
    private UserInvitationDatastoreHelper datastoreHelper;
    private TenantUserService tenantUserService;
    private ApplicationEventPublisher eventPublisher;
    private InvitationSender invitationSender;
    private DatabaseTenantInvitationService service;

    @BeforeEach
    void setUp() {
        store.clear();
        datastoreHelper = mock(UserInvitationDatastoreHelper.class);

        when(datastoreHelper.save(any(UserInvitation.class))).thenAnswer(inv -> {
            UserInvitation invitation = inv.getArgument(0);
            store.put(invitation.tokenHash(), invitation);
            if (failNextAcceptedSave.get() && invitation.status() == InvitationStatus.ACCEPTED) {
                failNextAcceptedSave.set(false);
                throw new OptimisticLockException("concurrent accept");
            }
            return invitation;
        });
        when(datastoreHelper.findByToken(anyString())).thenAnswer(inv ->
                Optional.ofNullable(store.get(inv.getArgument(0, String.class))));
        when(datastoreHelper.findPendingByTenantIdAndEmail(anyString(), anyString())).thenAnswer(inv -> {
            String tenantId = inv.getArgument(0);
            String email = inv.getArgument(1);
            return store.values().stream()
                    .filter(i -> i.tenantId().equals(tenantId) && i.email().equalsIgnoreCase(email)
                            && i.status() == InvitationStatus.PENDING)
                    .findFirst();
        });
        when(datastoreHelper.findByTenantIdAndStatus(anyString(), any(InvitationStatus.class))).thenAnswer(inv -> {
            String tenantId = inv.getArgument(0);
            InvitationStatus status = inv.getArgument(1);
            return new ArrayList<>(store.values().stream()
                    .filter(i -> i.tenantId().equals(tenantId) && i.status() == status)
                    .toList());
        });
        when(datastoreHelper.findByTenantIdAndEmail(anyString(), anyString())).thenAnswer(inv -> {
            String tenantId = inv.getArgument(0);
            String email = inv.getArgument(1);
            return store.values().stream()
                    .filter(i -> i.tenantId().equals(tenantId) && i.email().equalsIgnoreCase(email))
                    .toList();
        });
        when(datastoreHelper.deleteByToken(anyString())).thenAnswer(inv ->
                store.remove(inv.getArgument(0, String.class)) != null ? 1L : 0L);
        when(datastoreHelper.deleteByTenantId(anyString())).thenAnswer(inv -> {
            String tenantId = inv.getArgument(0);
            List<String> keys = store.values().stream()
                    .filter(i -> i.tenantId().equals(tenantId))
                    .map(UserInvitation::tokenHash)
                    .toList();
            keys.forEach(store::remove);
            return (long) keys.size();
        });
        when(datastoreHelper.findAllExpiredPending(any(Instant.class))).thenReturn(List.of());

        tenantUserService = mock(TenantUserService.class);
        when(tenantUserService.findByEmail(anyString(), anyString())).thenReturn(Optional.empty());
        when(tenantUserService.acceptInvitation(anyString(), anyString(), anyString(), any(TenantRole.class), any()))
                .thenAnswer(inv -> TenantUser.builder(inv.getArgument(1), inv.getArgument(0), inv.getArgument(2))
                        .role(inv.getArgument(3)).status(TenantUserStatus.ACTIVE).build());

        eventPublisher = mock(ApplicationEventPublisher.class);
        invitationSender = mock(InvitationSender.class);
        service = new DatabaseTenantInvitationService(
                datastoreHelper, tenantUserService, eventPublisher, invitationSender,
                "https://app.example.com/accept-invite");
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    private void authenticateAs(String tenantId, String email) {
        TenantContext.set(TenantDetails.builder(tenantId).build());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(email, "n/a", List.of()));
    }

    private TenantUser member(String email, TenantRole role, TenantUserStatus status) {
        return TenantUser.builder("u-" + email, TENANT, email).role(role).status(status).build();
    }

    // ── Token storage ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("invite stores only the SHA-256 hash, never the raw token")
    void invite_storesHashNotRawToken() {
        UserInvitation issued = service.invite(
                InvitationRequest.builder(TENANT, "user@example.com").build());

        String raw = issued.token();
        UserInvitation stored = store.get(InvitationTokens.hash(raw));

        assertThat(stored).isNotNull();
        assertThat(stored.getToken()).hasSize(64).isNotEqualTo(raw);
        assertThat(stored.getToken()).isEqualTo(InvitationTokens.hash(raw));
        assertThat(stored.rawToken()).isNull();
        assertThat(issued.tokenHash()).isEqualTo(stored.getToken());
    }

    @Test
    @DisplayName("toString never prints the token")
    void toString_redactsToken() {
        UserInvitation issued = service.invite(
                InvitationRequest.builder(TENANT, "user@example.com").build());

        assertThat(issued.toString())
                .doesNotContain(issued.token())
                .doesNotContain(issued.tokenHash());
    }

    // ── Invite validation ────────────────────────────────────────────────────

    @Test
    @DisplayName("invite rejects an email that is already a member")
    void invite_rejectsExistingMember() {
        when(tenantUserService.findByEmail(TENANT, "member@example.com"))
                .thenReturn(Optional.of(member("member@example.com", TenantRole.MEMBER, TenantUserStatus.ACTIVE)));

        assertThatThrownBy(() -> service.invite(
                InvitationRequest.builder(TENANT, "member@example.com").build()))
                .isInstanceOf(InvitationException.class);
    }

    @Test
    @DisplayName("invite rejects granting a role higher than the caller's own")
    void invite_rejectsRoleEscalation() {
        authenticateAs(TENANT, "admin@example.com");
        when(tenantUserService.findByEmail(TENANT, "admin@example.com"))
                .thenReturn(Optional.of(member("admin@example.com", TenantRole.ADMIN, TenantUserStatus.ACTIVE)));

        assertThatThrownBy(() -> service.invite(
                InvitationRequest.builder(TENANT, "new@example.com")
                        .platformRole(TenantRole.OWNER).build()))
                .isInstanceOf(InvitationException.class);

        assertThatCode(() -> service.invite(
                InvitationRequest.builder(TENANT, "new@example.com")
                        .platformRole(TenantRole.ADMIN).build()))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("invite rejects a mismatched tenant id")
    void invite_rejectsTenantMismatch() {
        TenantContext.set(TenantDetails.builder("other").build());

        assertThatThrownBy(() -> service.invite(
                InvitationRequest.builder(TENANT, "user@example.com").build()))
                .isInstanceOf(TenantMismatchException.class);
    }

    // ── Resend / rotate ──────────────────────────────────────────────────────

    @Test
    @DisplayName("resend rotates the token and invalidates the old one")
    void resend_rotatesToken() {
        UserInvitation first = service.invite(
                InvitationRequest.builder(TENANT, "user@example.com").build());
        String oldToken = first.token();

        UserInvitation second = service.resend(TENANT, "user@example.com");

        assertThat(second.token()).isNotEqualTo(oldToken);
        assertThat(service.findByToken(oldToken)).isEmpty();
        assertThat(service.findByToken(second.token())).isPresent();
        assertThat(second.tokenHash()).isEqualTo(InvitationTokens.hash(second.token()));
        verify(datastoreHelper).deleteByToken(InvitationTokens.hash(oldToken));
        verify(invitationSender, times(2)).send(any(UserInvitation.class), anyString());
    }

    @Test
    @DisplayName("rotateToken rotates the token for the current raw token")
    void rotateToken_rotatesToken() {
        UserInvitation first = service.invite(
                InvitationRequest.builder(TENANT, "user@example.com").build());

        UserInvitation second = service.rotateToken(TENANT, first.token());

        assertThat(second.token()).isNotEqualTo(first.token());
        assertThat(service.findByToken(first.token())).isEmpty();
        assertThat(service.findByToken(second.token())).isPresent();
    }

    // ── Atomic accept ────────────────────────────────────────────────────────

    @Test
    @DisplayName("a concurrent accept that loses the optimistic transition does not create a duplicate member")
    void accept_concurrentLoser_doesNotCreateDuplicateMember() {
        UserInvitation issued = service.invite(
                InvitationRequest.builder(TENANT, "user@example.com").build());
        failNextAcceptedSave.set(true);

        assertThatThrownBy(() -> service.accept(issued.token(), "pwd"))
                .isInstanceOf(InvitationAlreadyAcceptedException.class);

        verify(tenantUserService, never())
                .acceptInvitation(anyString(), anyString(), anyString(), any(TenantRole.class), any());
    }

    @Test
    @DisplayName("retrying accept after success is rejected and creates the member only once")
    void accept_retry_isIdempotent() {
        UserInvitation issued = service.invite(
                InvitationRequest.builder(TENANT, "user@example.com").build());

        service.accept(issued.token(), "pwd");
        assertThatThrownBy(() -> service.accept(issued.token(), "pwd"))
                .isInstanceOf(InvitationAlreadyAcceptedException.class);

        verify(tenantUserService, times(1))
                .acceptInvitation(anyString(), anyString(), anyString(), any(TenantRole.class), any());
    }

    // ── Guards ───────────────────────────────────────────────────────────────

    @Test
    @DisplayName("invite/revoke/deleteAll/resend carry @RequiresPermission guards")
    void operations_areGuarded() throws Exception {
        RequiresPermission inviteAnn = DatabaseTenantInvitationService.class
                .getMethod("invite", InvitationRequest.class).getAnnotation(RequiresPermission.class);
        assertThat(inviteAnn).isNotNull();
        assertThat(inviteAnn.value()).contains("USER_INVITE", "ADMIN");

        RequiresPermission revokeAnn = DatabaseTenantInvitationService.class
                .getMethod("revoke", String.class, String.class).getAnnotation(RequiresPermission.class);
        assertThat(revokeAnn).isNotNull();
        assertThat(revokeAnn.value()).contains("ADMIN");

        RequiresPermission deleteAllAnn = DatabaseTenantInvitationService.class
                .getMethod("deleteAll", String.class).getAnnotation(RequiresPermission.class);
        assertThat(deleteAllAnn).isNotNull();
        assertThat(deleteAllAnn.value()).contains("ADMIN");

        RequiresPermission resendAnn = DatabaseTenantInvitationService.class
                .getMethod("resend", String.class, String.class).getAnnotation(RequiresPermission.class);
        assertThat(resendAnn).isNotNull();
    }
}

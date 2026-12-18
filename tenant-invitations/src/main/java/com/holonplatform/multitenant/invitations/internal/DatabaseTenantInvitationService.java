package com.holonplatform.multitenant.invitations.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.invitations.InvitationAcceptedEvent;
import com.holonplatform.multitenant.invitations.InvitationRequest;
import com.holonplatform.multitenant.invitations.InvitationSender;
import com.holonplatform.multitenant.invitations.InvitationStatus;
import com.holonplatform.multitenant.invitations.InvitationTokens;
import com.holonplatform.multitenant.invitations.TenantInvitationService;
import com.holonplatform.multitenant.invitations.UserInvitation;
import com.holonplatform.multitenant.invitations.exception.InvitationAlreadyAcceptedException;
import com.holonplatform.multitenant.invitations.exception.InvitationException;
import com.holonplatform.multitenant.invitations.exception.InvitationExpiredException;
import com.holonplatform.multitenant.invitations.exception.InvitationNotFoundException;
import com.holonplatform.multitenant.permissions.SystemPermissionContext;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;
import com.holonplatform.multitenant.permissions.audit.AuditActors;
import com.holonplatform.multitenant.permissions.audit.TenantAccessChangeEvent;
import com.holonplatform.multitenant.permissions.audit.TenantAccessChangeType;
import com.holonplatform.multitenant.users.TenantRole;
import com.holonplatform.multitenant.users.TenantUser;
import com.holonplatform.multitenant.users.TenantUserService;
import com.holonplatform.multitenant.users.TenantUserStatus;
import jakarta.persistence.OptimisticLockException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Database-backed {@link TenantInvitationService} implementation using Holon Datastore.
 *
 * <p>Persists all invitation data to the relational database via
 * {@link UserInvitationDatastoreHelper}, preserving the business rules: email format validation,
 * duplicate-pending-invitation-per-email rejection, already-member rejection, role-escalation
 * prevention, expiry and already-accepted checks, silent no-op {@link #revoke(String, String)}
 * for non-pending/foreign-tenant invitations, and {@link #cleanupExpired()}.
 *
 * <h2>Token handling</h2>
 * <p>Invitations are addressed by the SHA-256 hash of the token ({@link InvitationTokens}). The
 * raw token is generated once, handed to the {@link InvitationSender}/caller, and never logged or
 * persisted. The PENDING → ACCEPTED transition uses optimistic locking so concurrent accepts are
 * serialised.
 */
@Service
public class DatabaseTenantInvitationService implements TenantInvitationService {

    private static final Logger log = LoggerFactory.getLogger(DatabaseTenantInvitationService.class);

    /** Attribute key used to store the CRM job role on the {@code TenantUser} created upon acceptance. */
    static final String JOB_ROLE_ATTRIBUTE = "job_role";

    /**
     * Minimal RFC 5322 email validator. Rejects clearly invalid addresses without
     * allowing header-injection characters ({@code \r}, {@code \n}).
     */
    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("^[^@\\s\\r\\n]+@[^@\\s\\r\\n]+\\.[^@\\s\\r\\n]+$");

    private final UserInvitationDatastoreHelper datastoreHelper;
    private final TenantUserService             tenantUserService;
    private final ApplicationEventPublisher     eventPublisher;
    private final InvitationSender              invitationSender;
    private final String                        acceptBaseUrl;

    public DatabaseTenantInvitationService(UserInvitationDatastoreHelper datastoreHelper,
                                           TenantUserService tenantUserService,
                                           ApplicationEventPublisher eventPublisher,
                                           InvitationSender invitationSender,
                                           String acceptBaseUrl) {
        this.datastoreHelper  = Objects.requireNonNull(datastoreHelper, "datastoreHelper must not be null");
        this.tenantUserService = Objects.requireNonNull(tenantUserService, "tenantUserService must not be null");
        this.eventPublisher    = Objects.requireNonNull(eventPublisher, "eventPublisher must not be null");
        this.invitationSender  = invitationSender;
        this.acceptBaseUrl     = acceptBaseUrl != null ? acceptBaseUrl : "";
    }

    // ── Invite ────────────────────────────────────────────────────────────────

    @Override
    @Transactional
    @RequiresPermission({"USER_INVITE", "ADMIN"})
    public UserInvitation invite(InvitationRequest request) {
        Objects.requireNonNull(request, "request must not be null");
        TenantContext.requireMatchingTenant(request.tenantId());

        // ── Security: validate email format ──────────────────────────────────
        if (!EMAIL_PATTERN.matcher(request.email()).matches()) {
            throw new InvitationException(
                    "Invalid email address: '" + request.email() + "'");
        }

        // ── Reject if the email is already a member of this tenant ───────────
        Optional<TenantUser> existingMember = SystemPermissionContext.callAsSystem(
                () -> tenantUserService.findByEmail(request.tenantId(), request.email()));
        if (existingMember.isPresent()) {
            throw new InvitationException("'" + request.email()
                    + "' is already a member of tenant '" + request.tenantId() + "'");
        }

        // ── Reject if a PENDING invitation already exists for this email+tenant ──
        if (datastoreHelper.findPendingByTenantIdAndEmail(request.tenantId(), request.email()).isPresent()) {
            throw new InvitationException("A pending invitation already exists for '"
                    + request.email() + "' in tenant '" + request.tenantId() + "'");
        }

        // ── Security: a caller cannot grant a role higher than their own ─────
        requireActorCanGrantRole(request.tenantId(), request.platformRole());

        String rawToken = InvitationTokens.generateRawToken();
        String tokenHash = InvitationTokens.hash(rawToken);
        UserInvitation persisted = UserInvitation.builder(tokenHash, request.tenantId(), request.email())
                .invitedByUserId(request.invitedByUserId())
                .platformRole(request.platformRole())
                .jobRole(request.jobRole())
                .validity(request.validity())
                .attributes(request.attributes())
                .build();

        datastoreHelper.save(persisted);

        log.info("Invitation created for '{}' in tenant '{}' (expires: {})",
                request.email(), request.tenantId(), persisted.expiresAt());

        // No TenantUser exists yet, so the invitee's email is the audit subject — and the event is
        // an invitation event, not a membership change: nothing has been granted yet.
        publishAccessChange(request.tenantId(), TenantAccessChangeType.INVITATION_CREATED, request.email(),
                "Invited as " + request.platformRole() + " (invitation pending)");

        UserInvitation issued = persisted.withRawToken(rawToken);
        sendInvitation(issued, rawToken);
        return issued;
    }

    // ── Accept ────────────────────────────────────────────────────────────────

    @Override
    @Transactional
    public TenantUser accept(String token, String rawPassword) {
        Objects.requireNonNull(token, "token must not be null");

        String tokenHash = InvitationTokens.hash(token);

        // ── Step 1: read the current invitation (fail-fast if unknown) ────────
        UserInvitation invitation = datastoreHelper.findByToken(tokenHash)
                .orElseThrow(() -> new InvitationNotFoundException(token));
        if (invitation.status() != InvitationStatus.PENDING) {
            throw new InvitationAlreadyAcceptedException(token, invitation.status().name());
        }
        if (invitation.isExpired()) {
            datastoreHelper.save(invitation.withStatus(InvitationStatus.EXPIRED));
            throw new InvitationExpiredException(token);
        }
        TenantContext.requireMatchingTenant(invitation.tenantId());

        // ── Step 2: PENDING → ACCEPTED (optimistic, atomic with user creation) ─
        UserInvitation acceptedInv = invitation.accepted();
        try {
            datastoreHelper.save(acceptedInv);
        } catch (OptimisticLockingFailureException | OptimisticLockException ex) {
            // A concurrent accept won the transition. Treat it as an idempotent retry: report
            // the final state instead of creating a second member.
            InvitationStatus current = datastoreHelper.findByToken(tokenHash)
                    .map(UserInvitation::status)
                    .orElse(InvitationStatus.ACCEPTED);
            throw new InvitationAlreadyAcceptedException(token, current.name());
        }

        // ── Step 3: Create and activate the user ─────────────────────────────
        // Deliberately the single acceptInvitation(...) call, NOT invite() + activate():
        // the invitee is unauthenticated (they hold only the token validated in Step 1), and
        // both of those methods are @RequiresPermission-gated, so composing them here made
        // every acceptance fail with PermissionDeniedException.
        String userId = UUID.randomUUID().toString();
        Map<String, String> userAttributes = new HashMap<>();
        if (invitation.jobRole() != null && !invitation.jobRole().isBlank()) {
            userAttributes.put(JOB_ROLE_ATTRIBUTE, invitation.jobRole());
        }
        TenantUser active = tenantUserService.acceptInvitation(
                invitation.tenantId(), userId, invitation.email(), invitation.platformRole(), userAttributes);

        log.info("Invitation accepted: user '{}' joined tenant '{}'", invitation.email(), invitation.tenantId());
        // This records the invitation being consumed. The membership it created is announced
        // separately by tenantUserService.acceptInvitation(...) as USER_ADDED; emitting USER_ADDED
        // here as well produced two "user added" audit entries per acceptance.
        publishAccessChange(invitation.tenantId(), TenantAccessChangeType.INVITATION_ACCEPTED,
                invitation.email(), "Accepted invitation as " + invitation.platformRole());
        eventPublisher.publishEvent(new InvitationAcceptedEvent(this, acceptedInv, active, rawPassword));
        return active;
    }

    // ── Revoke / Query ────────────────────────────────────────────────────────

    @Override
    @Transactional
    @RequiresPermission({"USER_MANAGE", "USER_INVITE", "ADMIN"})
    public void revoke(String tenantId, String token) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(token, "token must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        Optional<UserInvitation> found = datastoreHelper.findByToken(InvitationTokens.hash(token));
        if (found.isPresent()) {
            UserInvitation inv = found.get();
            if (inv.tenantId().equals(tenantId) && inv.status() == InvitationStatus.PENDING) {
                datastoreHelper.save(inv.withStatus(InvitationStatus.REVOKED));
                log.info("Invitation revoked for '{}' in tenant '{}'", inv.email(), tenantId);
                // Revocation withdraws a pending invite; no TenantUser exists yet, so the
                // subject is the invitee's email. It must not be USER_REMOVED: the session
                // revocation listener reacts to that by revoking sessions for the subject, and
                // there is no member — let alone a live session — behind an invitation.
                publishAccessChange(tenantId, TenantAccessChangeType.INVITATION_REVOKED, inv.email(),
                        "Invitation revoked");
            }
        }
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UserInvitation> findByToken(String token) {
        Objects.requireNonNull(token, "token must not be null");
        return datastoreHelper.findByToken(InvitationTokens.hash(token));
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserInvitation> findPendingByTenant(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        return datastoreHelper.findByTenantIdAndStatus(tenantId, InvitationStatus.PENDING);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserInvitation> findByEmail(String tenantId, String email) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        return datastoreHelper.findByTenantIdAndEmail(tenantId, email);
    }

    @Override
    @Transactional
    public int cleanupExpired() {
        List<UserInvitation> expired = datastoreHelper.findAllExpiredPending(Instant.now());
        for (UserInvitation inv : expired) {
            datastoreHelper.save(inv.withStatus(InvitationStatus.EXPIRED));
        }
        int count = expired.size();
        if (count > 0) {
            log.info("Expired {} pending invitation(s)", count);
        }
        return count;
    }

    @Override
    @Transactional
    @RequiresPermission("ADMIN")
    public void deleteAll(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        long count = datastoreHelper.deleteByTenantId(tenantId);
        log.debug("Deleted {} invitation(s) for tenant '{}'", count, tenantId);
    }

    // ── Resend / rotate token ────────────────────────────────────────────────

    @Override
    @Transactional
    @RequiresPermission({"USER_INVITE", "ADMIN"})
    public UserInvitation resend(String tenantId, String email) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(email, "email must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        UserInvitation pending = datastoreHelper.findPendingByTenantIdAndEmail(tenantId, email)
                .orElseThrow(() -> new InvitationException("No pending invitation for '" + email
                        + "' in tenant '" + tenantId + "'"));
        return rotate(pending, tenantId);
    }

    @Override
    @Transactional
    @RequiresPermission({"USER_INVITE", "ADMIN"})
    public UserInvitation rotateToken(String tenantId, String rawToken) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(rawToken, "rawToken must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        UserInvitation current = datastoreHelper.findByToken(InvitationTokens.hash(rawToken))
                .orElseThrow(() -> new InvitationNotFoundException(rawToken));
        if (!current.tenantId().equals(tenantId)) {
            throw new InvitationException("Invitation does not belong to tenant '" + tenantId + "'");
        }
        if (current.status() != InvitationStatus.PENDING) {
            throw new InvitationAlreadyAcceptedException(rawToken, current.status().name());
        }
        return rotate(current, tenantId);
    }

    private UserInvitation rotate(UserInvitation current, String tenantId) {
        Duration validity = Duration.between(current.createdAt(), current.expiresAt());
        if (validity.isZero() || validity.isNegative()) {
            validity = Duration.ofHours(48);
        }

        String rawToken = InvitationTokens.generateRawToken();
        String tokenHash = InvitationTokens.hash(rawToken);
        UserInvitation replacement = UserInvitation.builder(tokenHash, current.tenantId(), current.email())
                .invitedByUserId(current.invitedByUserId())
                .platformRole(current.platformRole())
                .jobRole(current.jobRole())
                .createdAt(Instant.now())
                .validity(validity)
                .attributes(current.attributes())
                .build();

        datastoreHelper.deleteByToken(current.tokenHash());
        datastoreHelper.save(replacement);
        log.info("Rotated invitation token for '{}' in tenant '{}'", current.email(), tenantId);

        UserInvitation issued = replacement.withRawToken(rawToken);
        sendInvitation(issued, rawToken);
        return issued;
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /**
     * Sends the invitation email if a sender is configured. The raw token is only placed in the
     * link passed to the sender; it is never logged.
     */
    private void sendInvitation(UserInvitation issued, String rawToken) {
        if (invitationSender != null) {
            String link = acceptBaseUrl + "/" + rawToken;
            try {
                invitationSender.send(issued, link);
                log.debug("Invitation email sent to '{}' for tenant '{}'",
                        issued.email(), issued.tenantId());
            } catch (Exception ex) {
                log.error("Failed to send invitation email to '{}' for tenant '{}': {}",
                        issued.email(), issued.tenantId(), ex.getClass().getSimpleName());
            }
        } else {
            log.warn("No InvitationSender bean found — invitation created for '{}' in tenant '{}' "
                    + "but no email was sent.", issued.email(), issued.tenantId());
        }
    }

    /**
     * Publishes a membership access-change event for audit listeners. When a transaction is
     * active the event is registered for {@code afterCommit}, so a rolled-back mutation leaves no
     * audit trail; otherwise it is published immediately. Best-effort: a listener failure must
     * not roll back an operation that already succeeded.
     */
    private void publishAccessChange(String tenantId, TenantAccessChangeType type,
                                     String subject, String detail) {
        if (eventPublisher == null) {
            return;
        }
        // Resolve the actor at mutation time: the after-commit callback can run after the
        // request's authentication has already been cleared from the security context.
        String actor = AuditActors.currentActor();
        Runnable publish = () -> {
            try {
                eventPublisher.publishEvent(new TenantAccessChangeEvent(
                        this, tenantId, type, subject, detail, actor));
            } catch (RuntimeException e) {
                log.warn("Failed to publish access-change event {} for tenant '{}'", type, tenantId, e);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    publish.run();
                }
            });
        } else {
            publish.run();
        }
    }

    /**
     * Ensures an authenticated caller cannot grant a role higher than their own membership role.
     * No authenticated principal means the {@code @RequiresPermission} guard owns authorization;
     * callers inside {@link SystemPermissionContext} are explicit system/seeding code.
     */
    private void requireActorCanGrantRole(String tenantId, TenantRole requestedRole) {
        if (SystemPermissionContext.isSystemCall()) {
            return;
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()
                || auth instanceof AnonymousAuthenticationToken
                || auth.getName() == null || auth.getName().isBlank()) {
            return;
        }
        TenantUser actor = SystemPermissionContext.callAsSystem(
                        () -> tenantUserService.findByEmail(tenantId, auth.getName()))
                .orElseThrow(() -> new InvitationException(
                        "Authenticated actor '" + auth.getName()
                                + "' is not a member of tenant '" + tenantId + "'"));
        if (actor.getStatus() != TenantUserStatus.ACTIVE) {
            throw new InvitationException("Authenticated actor '" + auth.getName()
                    + "' is not an active member of tenant '" + tenantId + "'");
        }
        if (!actor.getRole().isAtLeast(requestedRole)) {
            throw new InvitationException("Role '" + actor.getRole()
                    + "' cannot invite a user with role '" + requestedRole + "'");
        }
    }
}

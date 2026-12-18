package com.holonplatform.multitenant.users.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.permissions.SystemPermissionContext;
import com.holonplatform.multitenant.permissions.TenantPermissionService;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;
import com.holonplatform.multitenant.permissions.audit.AuditActors;
import com.holonplatform.multitenant.permissions.audit.TenantAccessChangeEvent;
import com.holonplatform.multitenant.permissions.audit.TenantAccessChangeType;
import com.holonplatform.multitenant.users.TenantRole;
import com.holonplatform.multitenant.users.TenantUser;
import com.holonplatform.multitenant.users.TenantUserException;
import com.holonplatform.multitenant.users.TenantUserService;
import com.holonplatform.multitenant.users.TenantUserStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Database-backed {@link TenantUserService} implementation using Holon Datastore.
 *
 * <p>Persists all tenant user data to the relational database via Holon's Datastore.
 * Supports role-based access control, user status management, and soft deletion.
 *
 * <h2>Authorization &amp; tenant scope</h2>
 * <p>Every tenant-scoped method validates the caller-supplied {@code tenantId} against
 * {@link TenantContext#requireMatchingTenant(String)}. Every membership mutation
 * ({@code activate}, {@code suspend}, {@code remove}, {@code changeRole}) additionally requires
 * an authenticated actor whose role is at least as high as the target's current role, unless the
 * call is an explicit {@link SystemPermissionContext} system call; self-targeting is not exempt
 * from the role hierarchy, and the sole OWNER can never be suspended, removed or demoted.
 * Status and role changes invalidate the permission service's cached user→role resolution so
 * suspensions take effect immediately.
 *
 * <h2>Access-change audit events</h2>
 * <p>When an {@code ApplicationEventPublisher} is supplied, every membership mutation publishes
 * a {@code TenantAccessChangeEvent} (after the transaction commits, when one is active) so an
 * audit listener can record who changed whose access and when.
 */
@Service
public class DatabaseTenantUserService implements TenantUserService {

    private static final Logger log = LoggerFactory.getLogger(DatabaseTenantUserService.class);

    /** Default number of consecutive failed logins before an account is locked. */
    public static final int DEFAULT_MAX_FAILED_LOGIN_ATTEMPTS = 5;

    /** Default lockout duration after too many failed logins. */
    public static final Duration DEFAULT_LOCKOUT_DURATION = Duration.ofMinutes(15);

    private final TenantUserDatastoreHelper datastoreHelper;
    private final TenantPermissionService permissionService;
    private final int maxFailedLoginAttempts;
    private final Duration lockoutDuration;
    /** Optional: without one, membership mutations simply leave no audit event. */
    private final ApplicationEventPublisher eventPublisher;

    public DatabaseTenantUserService(TenantUserDatastoreHelper datastoreHelper) {
        this(datastoreHelper, null, DEFAULT_MAX_FAILED_LOGIN_ATTEMPTS, DEFAULT_LOCKOUT_DURATION, null);
    }

    /**
     * Creates the service with an optional permission service used to invalidate cached user
     * role resolutions whenever a membership's status or role changes.
     */
    public DatabaseTenantUserService(TenantUserDatastoreHelper datastoreHelper,
            TenantPermissionService permissionService) {
        this(datastoreHelper, permissionService, DEFAULT_MAX_FAILED_LOGIN_ATTEMPTS, DEFAULT_LOCKOUT_DURATION, null);
    }

    /**
     * Creates the service with explicit login-lockout configuration.
     *
     * @param maxFailedLoginAttempts consecutive failures that trigger a lockout; must be positive
     * @param lockoutDuration        how long the account stays locked; must be positive
     */
    public DatabaseTenantUserService(TenantUserDatastoreHelper datastoreHelper,
            TenantPermissionService permissionService,
            int maxFailedLoginAttempts,
            Duration lockoutDuration) {
        this(datastoreHelper, permissionService, maxFailedLoginAttempts, lockoutDuration, null);
    }

    /**
     * Creates the service with login-lockout configuration and an optional publisher used to emit
     * {@link TenantAccessChangeEvent}s for membership mutations.
     *
     * @param eventPublisher publishes access-change events; may be null (no audit trail)
     */
    public DatabaseTenantUserService(TenantUserDatastoreHelper datastoreHelper,
            TenantPermissionService permissionService,
            ApplicationEventPublisher eventPublisher) {
        this(datastoreHelper, permissionService, DEFAULT_MAX_FAILED_LOGIN_ATTEMPTS, DEFAULT_LOCKOUT_DURATION,
                eventPublisher);
    }

    /**
     * Creates the service with explicit login-lockout configuration and an optional audit-event
     * publisher.
     *
     * @param maxFailedLoginAttempts consecutive failures that trigger a lockout; must be positive
     * @param lockoutDuration        how long the account stays locked; must be positive
     * @param eventPublisher         publishes access-change events; may be null (no audit trail)
     */
    public DatabaseTenantUserService(TenantUserDatastoreHelper datastoreHelper,
            TenantPermissionService permissionService,
            int maxFailedLoginAttempts,
            Duration lockoutDuration,
            ApplicationEventPublisher eventPublisher) {
        this.datastoreHelper = Objects.requireNonNull(datastoreHelper, "datastoreHelper must not be null");
        this.permissionService = permissionService;
        this.eventPublisher = eventPublisher;
        if (maxFailedLoginAttempts <= 0) {
            throw new IllegalArgumentException("maxFailedLoginAttempts must be positive");
        }
        if (lockoutDuration == null || lockoutDuration.isZero() || lockoutDuration.isNegative()) {
            throw new IllegalArgumentException("lockoutDuration must be positive");
        }
        this.maxFailedLoginAttempts = maxFailedLoginAttempts;
        this.lockoutDuration = lockoutDuration;
    }

    // -- Write -----------------------------------------------------------------

    @Override
    @Transactional
    @RequiresPermission({"USER_INVITE", "ADMIN"})
    public TenantUser invite(String tenantId, String userId, String email, TenantRole role) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(email, "email must not be null");
        Objects.requireNonNull(role, "role must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        // Creating a membership is a grant of access, so it obeys the same rank rule as
        // activate/suspend/remove: an authenticated caller cannot mint a role above their own.
        requireActorCanGrantRole(tenantId, role);

        Optional<TenantUser> existing = datastoreHelper.findById(userId, tenantId);
        if (existing.isPresent()) {
            throw new TenantUserException(
                    "User '" + userId + "' already belongs to tenant '" + tenantId + "'",
                    tenantId, userId);
        }

        TenantUser user = TenantUser.builder(userId, tenantId, normalizeEmail(email))
                .role(role)
                .status(TenantUserStatus.INVITED)
                .build();

        datastoreHelper.save(user);
        log.info("Invited user '{}' ({}) to tenant '{}' as {}", userId, email, tenantId, role);
        publishAccessChange(tenantId, TenantAccessChangeType.USER_ADDED, userId,
                "Invited as " + role);
        return user;
    }

    @Override
    @Transactional
    public TenantUser acceptInvitation(String tenantId, String userId, String email, TenantRole role,
            Map<String, String> attributes) {
        // Deliberately NOT @RequiresPermission-gated — see TenantUserService#acceptInvitation.
        // The caller authorises this by validating the invitation token first.
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(email, "email must not be null");
        Objects.requireNonNull(role, "role must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        Optional<TenantUser> existing = datastoreHelper.findById(userId, tenantId);
        if (existing.isPresent()) {
            throw new TenantUserException(
                    "User '" + userId + "' already belongs to tenant '" + tenantId + "'",
                    tenantId, userId);
        }

        // A membership is unique per (tenant, email), enforced by UQ_TENANT_EMAIL. Checking it
        // here turns what would otherwise surface as a raw constraint-violation SQL error into
        // the domain exception callers can actually act on — which matters because this method
        // is the ungated bootstrap path, used by signup to create a workspace owner and by the
        // invitation flow to admit a new member, both of which may legitimately be retried.
        if (datastoreHelper.findByTenantIdAndEmailIgnoreCase(tenantId, email).isPresent()) {
            throw new TenantUserException(
                    "A user with email '" + email + "' already belongs to tenant '" + tenantId + "'",
                    tenantId, userId);
        }

        TenantUser.Builder builder = TenantUser.builder(userId, tenantId, normalizeEmail(email))
                .role(role)
                .status(TenantUserStatus.ACTIVE)
                // Accepting a valid, single-use invitation (or the signup bootstrap path) proves
                // control of the email address, so the membership starts out verified.
                .emailVerified(true);
        if (attributes != null) {
            attributes.forEach((k, v) -> {
                if (k != null && v != null) {
                    builder.attribute(k, v);
                }
            });
        }
        TenantUser user = builder.build();

        datastoreHelper.save(user);
        log.info("Invitation accepted — user '{}' ({}) joined tenant '{}' as {}", userId, email, tenantId, role);
        publishAccessChange(tenantId, TenantAccessChangeType.USER_ADDED, userId,
                "Joined as " + role);
        return user;
    }

    @Override
    @Transactional
    @RequiresPermission({"USER_MANAGE", "ADMIN"})
    public TenantUser activate(String tenantId, String userId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        TenantUser user = requireUser(tenantId, userId);
        if (user.getStatus() == TenantUserStatus.REMOVED) {
            throw new TenantUserException("Cannot activate removed user", tenantId, userId);
        }

        requireActorAtLeastTarget(tenantId, user, "activate");

        user.setStatus(TenantUserStatus.ACTIVE);
        datastoreHelper.save(user);
        invalidatePermissionCache(tenantId, user.getEmail());
        log.info("Activated user '{}' in tenant '{}'", userId, tenantId);
        publishAccessChange(tenantId, TenantAccessChangeType.USER_ACTIVATED, userId, "Activated");
        return user;
    }

    @Override
    @Transactional
    @RequiresPermission({"USER_MANAGE", "ADMIN"})
    public TenantUser suspend(String tenantId, String userId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        TenantUser user = requireUser(tenantId, userId);
        if (user.getStatus() != TenantUserStatus.ACTIVE) {
            throw new TenantUserException(
                    "Only ACTIVE users can be suspended; current status: " + user.getStatus(),
                    tenantId, userId);
        }

        requireNotSoleOwner(tenantId, user, "suspend");
        requireActorAtLeastTarget(tenantId, user, "suspend");

        user.setStatus(TenantUserStatus.SUSPENDED);
        datastoreHelper.save(user);
        invalidatePermissionCache(tenantId, user.getEmail());
        log.info("Suspended user '{}' in tenant '{}'", userId, tenantId);
        publishAccessChange(tenantId, TenantAccessChangeType.USER_SUSPENDED, userId, "Suspended");
        return user;
    }

    @Override
    @Transactional
    @RequiresPermission("ADMIN")
    public void remove(String tenantId, String userId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        TenantUser user = requireUser(tenantId, userId);

        requireNotSoleOwner(tenantId, user, "remove");
        requireActorAtLeastTarget(tenantId, user, "remove");

        user.setStatus(TenantUserStatus.REMOVED);
        datastoreHelper.save(user);
        invalidatePermissionCache(tenantId, user.getEmail());
        log.info("Removed user '{}' from tenant '{}'", userId, tenantId);
        publishAccessChange(tenantId, TenantAccessChangeType.USER_REMOVED, userId, "Removed");
    }

    @Override
    @Transactional
    @RequiresPermission("ADMIN")
    public TenantUser changeRole(String tenantId, String userId, TenantRole newRole) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(newRole, "newRole must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        TenantUser user = requireUser(tenantId, userId);
        TenantRole currentRole = user.getRole();

        if (currentRole == TenantRole.OWNER && newRole != TenantRole.OWNER) {
            if (countNonRemovedByRole(tenantId, TenantRole.OWNER) <= 1) {
                throw new TenantUserException(
                        "Cannot demote the sole OWNER of tenant '" + tenantId + "'",
                        tenantId, userId);
            }
        }

        if (!SystemPermissionContext.isSystemCall()) {
            TenantUser actor = requireActiveActor(tenantId);
            boolean self = Objects.equals(actor.getUserId(), user.getUserId())
                    || (actor.getEmail() != null && actor.getEmail().equalsIgnoreCase(user.getEmail()));
            if (self && newRole.ordinal() > currentRole.ordinal()) {
                throw new TenantUserException(
                        "A user cannot promote themselves from " + currentRole + " to " + newRole,
                        tenantId, userId);
            }
            if (!actor.getRole().isAtLeast(currentRole) || !actor.getRole().isAtLeast(newRole)) {
                throw new TenantUserException(
                        "Actor role " + actor.getRole() + " cannot change role of a " + currentRole
                                + " user to " + newRole,
                        tenantId, userId);
            }
        }

        user.setRole(newRole);
        datastoreHelper.save(user);
        invalidatePermissionCache(tenantId, user.getEmail());
        log.info("Changed role of user '{}' in tenant '{}' to {}", userId, tenantId, newRole);
        publishAccessChange(tenantId, TenantAccessChangeType.USER_ROLE_CHANGED, userId,
                currentRole + " -> " + newRole);
        return user;
    }

    @Override
    @Transactional
    public void recordLogin(String tenantId, String userId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        findById(tenantId, userId).ifPresent(user -> {
            user.setLastLoginAt(Instant.now());
            // A successful login clears the consecutive-failure counter and any lockout marker.
            user.setFailedLoginAttempts(0);
            user.setLockedUntil(null);
            datastoreHelper.save(user);
            log.debug("Recorded login for user '{}' in tenant '{}'", userId, tenantId);
        });
    }

    @Override
    @Transactional
    public void recordFailedLogin(String tenantId, String email) {
        // Deliberately NOT @RequiresPermission-gated: this runs on the failed-authentication path
        // before any principal is authenticated, and must never throw for an unknown account.
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(email, "email must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        datastoreHelper.findByTenantIdAndEmailIgnoreCase(tenantId, normalizeEmail(email))
                .filter(user -> user.getStatus() != TenantUserStatus.REMOVED)
                .ifPresent(user -> {
                    Instant now = Instant.now();
                    if (user.isLockedAt(now)) {
                        // Already locked: keep the existing lock expiry, do not extend it on every
                        // further failure (which would let an attacker extend a lock indefinitely).
                        return;
                    }
                    int attempts = user.getFailedLoginAttempts() + 1;
                    user.setFailedLoginAttempts(attempts);
                    if (attempts >= maxFailedLoginAttempts) {
                        user.setLockedUntil(now.plus(lockoutDuration));
                        log.warn("Locked user '{}' in tenant '{}' until {} after {} failed login attempts",
                                user.getUserId(), tenantId, user.getLockedUntil(), attempts);
                    }
                    datastoreHelper.save(user);
                });
    }

    @Override
    @Transactional
    public void markEmailVerified(String tenantId, String email) {
        // Deliberately NOT @RequiresPermission-gated: email verification is proved by a single-use
        // token, not by an authenticated principal.
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(email, "email must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        TenantUser user = datastoreHelper.findByTenantIdAndEmailIgnoreCase(tenantId, normalizeEmail(email))
                .filter(candidate -> candidate.getStatus() != TenantUserStatus.REMOVED)
                .orElseThrow(() -> new TenantUserException(
                        "User with email '" + email + "' not found in tenant '" + tenantId + "'",
                        tenantId, null));
        if (!user.isEmailVerified()) {
            user.setEmailVerified(true);
            datastoreHelper.save(user);
            log.info("Email verified for user '{}' in tenant '{}'", user.getUserId(), tenantId);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isEmailVerified(String tenantId, String email) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(email, "email must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        return datastoreHelper.findByTenantIdAndEmailIgnoreCase(tenantId, normalizeEmail(email))
                .filter(user -> user.getStatus() != TenantUserStatus.REMOVED)
                .map(TenantUser::isEmailVerified)
                .orElse(false);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isLocked(String tenantId, String email) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(email, "email must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        Instant now = Instant.now();
        return datastoreHelper.findByTenantIdAndEmailIgnoreCase(tenantId, normalizeEmail(email))
                .filter(user -> user.getStatus() != TenantUserStatus.REMOVED)
                .map(user -> user.isLockedAt(now))
                .orElse(false);
    }

    // -- Read ------------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    @RequiresPermission({"USER_VIEW", "ADMIN"})
    public Optional<TenantUser> findById(String tenantId, String userId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(userId, "userId must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        return datastoreHelper.findById(userId, tenantId)
                .filter(u -> u.getStatus() != TenantUserStatus.REMOVED);
    }

    @Override
    @Transactional(readOnly = true)
    @RequiresPermission({"USER_VIEW", "ADMIN"})
    public Optional<TenantUser> findByEmail(String tenantId, String email) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(email, "email must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        return datastoreHelper.findByTenantIdAndEmailIgnoreCase(tenantId, normalizeEmail(email))
                .filter(u -> u.getStatus() != TenantUserStatus.REMOVED);
    }

    @Override
    @Transactional(readOnly = true)
    @RequiresPermission({"USER_VIEW", "ADMIN"})
    public List<TenantUser> findByTenant(String tenantId, int offset, int limit) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        validatePagination(offset, limit);
        TenantContext.requireMatchingTenant(tenantId);

        return datastoreHelper.findByTenantId(tenantId).stream()
                .filter(u -> u.getStatus() != TenantUserStatus.REMOVED)
                .skip(offset)
                .limit(limit)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    @RequiresPermission({"USER_VIEW", "ADMIN"})
    public List<TenantUser> findByRole(String tenantId, TenantRole role, int offset, int limit) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(role, "role must not be null");
        validatePagination(offset, limit);
        TenantContext.requireMatchingTenant(tenantId);

        return datastoreHelper.findByTenantIdAndRole(tenantId, role).stream()
                .filter(u -> u.getStatus() != TenantUserStatus.REMOVED)
                .skip(offset)
                .limit(limit)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    @RequiresPermission({"USER_VIEW", "ADMIN"})
    public List<TenantUser> findByStatus(String tenantId, TenantUserStatus status, int offset, int limit) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(status, "status must not be null");
        validatePagination(offset, limit);
        TenantContext.requireMatchingTenant(tenantId);

        return datastoreHelper.findByTenantIdAndStatus(tenantId, status).stream()
                .skip(offset)
                .limit(limit)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    @RequiresPermission({"USER_VIEW", "ADMIN"})
    public long count(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        List<TenantUser> all = datastoreHelper.findByTenantId(tenantId);
        if (!all.isEmpty()) {
            return all.stream()
                    .filter(u -> u.getStatus() != TenantUserStatus.REMOVED)
                    .count();
        }
        return datastoreHelper.countByTenantId(tenantId);
    }

    @Override
    @Transactional(readOnly = true)
    @RequiresPermission({"USER_VIEW", "ADMIN"})
    public long countByStatus(String tenantId, TenantUserStatus status) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(status, "status must not be null");
        TenantContext.requireMatchingTenant(tenantId);
        return datastoreHelper.countByTenantIdAndStatus(tenantId, status);
    }

    // -- Lifecycle ---------------------------------------------------------------

    @Override
    @Transactional
    @RequiresPermission("ADMIN")
    public void deleteAll(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        long count = datastoreHelper.deleteByTenantId(tenantId);
        log.info("Hard-deleted {} user records for tenant '{}'", count, tenantId);
    }

    // -- Helpers ---------------------------------------------------------------

    private TenantUser requireUser(String tenantId, String userId) {
        return findById(tenantId, userId)
                .orElseThrow(() -> new TenantUserException(
                        "User '" + userId + "' not found in tenant '" + tenantId + "'",
                        tenantId, userId));
    }

    /**
     * Resolves the authenticated actor's active membership in the tenant. Fails closed when there
     * is no authenticated principal or the principal is not an active member.
     */
    private TenantUser requireActiveActor(String tenantId) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()
                || auth instanceof AnonymousAuthenticationToken
                || auth.getName() == null || auth.getName().isBlank()) {
            throw new TenantUserException(
                    "An authenticated tenant member is required for this operation", tenantId, null);
        }
        return datastoreHelper.findByTenantIdAndEmailIgnoreCase(tenantId, auth.getName())
                .filter(u -> u.getStatus() != TenantUserStatus.REMOVED)
                .filter(u -> u.getStatus() == TenantUserStatus.ACTIVE)
                .orElseThrow(() -> new TenantUserException(
                        "Authenticated actor '" + auth.getName()
                                + "' is not an active member of tenant '" + tenantId + "'",
                        tenantId, null));
    }

    /**
     * Applies the rank rule to the creation of a membership: unless this is an explicit system
     * call, an authenticated caller may not create a user whose role outranks their own.
     *
     * <p>Unlike {@link #requireActorAtLeastTarget}, a thread with no authenticated principal is
     * left to the {@code @RequiresPermission} gate on {@code invite} rather than rejected here.
     * The gate already denies it — {@code currentUserHasPermission} resolves no membership for an
     * anonymous principal and returns false — and this method is a defence-in-depth check against
     * escalation by an authenticated actor, not the authorization decision itself. Rejecting
     * here as well would break framework bootstrap paths that call {@code invite} outside a
     * request (seeding, data migration) and would not close any hole the gate leaves open.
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
        TenantUser actor = requireActiveActor(tenantId);
        if (!actor.getRole().isAtLeast(requestedRole)) {
            throw new TenantUserException(
                    "Actor role " + actor.getRole() + " cannot invite a " + requestedRole + " user",
                    tenantId, null);
        }
    }

    /**
     * Applies the actor-rank rule shared by {@code activate}/{@code suspend}/{@code remove} and
     * {@code changeRole}: unless this is an explicit system call, the authenticated actor must be
     * an active member whose role is at least as high as the target's current role. The rule is
     * enforced even when actor and target are the same membership — self-targeting is not an
     * exemption from the role hierarchy (the sole-OWNER guards protect the remaining case).
     */
    private void requireActorAtLeastTarget(String tenantId, TenantUser target, String action) {
        if (SystemPermissionContext.isSystemCall()) {
            return;
        }
        TenantUser actor = requireActiveActor(tenantId);
        if (!actor.getRole().isAtLeast(target.getRole())) {
            throw new TenantUserException(
                    "Actor role " + actor.getRole() + " cannot " + action + " a " + target.getRole()
                            + " user",
                    tenantId, target.getUserId());
        }
    }

    /**
     * Rejects suspending or removing an OWNER when no other non-REMOVED OWNER exists, so a
     * tenant can never be left without an owner. Applies to system calls too.
     */
    private void requireNotSoleOwner(String tenantId, TenantUser target, String action) {
        if (target.getRole() == TenantRole.OWNER
                && countNonRemovedByRole(tenantId, TenantRole.OWNER) <= 1) {
            throw new TenantUserException(
                    "Cannot " + action + " the sole OWNER of tenant '" + tenantId + "'",
                    tenantId, target.getUserId());
        }
    }

    /**
     * Publishes a membership access-change event. When a transaction is active the event is
     * registered for {@code afterCommit}, so a mutation that rolls back leaves no audit trail;
     * otherwise (no transaction, e.g. direct unit-of-work call) it is published immediately.
     * Best-effort: a listener failure must not roll back a mutation that already succeeded.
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

    private long countNonRemovedByRole(String tenantId, TenantRole role) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(role, "role must not be null");
        List<TenantUser> holders = datastoreHelper.findByTenantIdAndRole(tenantId, role);
        if (!holders.isEmpty()) {
            return holders.stream()
                    .filter(u -> u.getStatus() != TenantUserStatus.REMOVED)
                    .count();
        }
        return datastoreHelper.countByTenantIdAndRole(tenantId, role);
    }

    private void invalidatePermissionCache(String tenantId, String email) {
        if (permissionService != null && email != null) {
            permissionService.invalidateUserCache(tenantId, email);
        }
    }

    private static String normalizeEmail(String email) {
        return email == null ? null : email.trim().toLowerCase(Locale.ROOT);
    }

    private void validatePagination(int offset, int limit) {
        if (offset < 0) {
            throw new IllegalArgumentException("offset must not be negative");
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be greater than zero");
        }
    }
}

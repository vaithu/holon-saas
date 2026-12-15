package com.holonplatform.multitenant.signup.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantIdentifiers;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.onboarding.TenantOnboardingRequest;
import com.holonplatform.multitenant.onboarding.TenantOnboardingResult;
import com.holonplatform.multitenant.onboarding.TenantOnboardingService;
import com.holonplatform.multitenant.onboarding.TenantRepository;
import com.holonplatform.multitenant.onboarding.exception.TenantAlreadyExistsException;
import com.holonplatform.multitenant.signup.AccountCredentialsStore;
import com.holonplatform.multitenant.signup.SignupException;
import com.holonplatform.multitenant.signup.SignupRequest;
import com.holonplatform.multitenant.signup.SignupService;
import com.holonplatform.multitenant.users.TenantRole;
import com.holonplatform.multitenant.users.TenantUser;
import com.holonplatform.multitenant.users.TenantUserException;
import com.holonplatform.multitenant.users.TenantUserService;
import com.holonplatform.multitenant.users.TenantUserStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Default {@link SignupService} implementation. See the interface Javadoc for the
 * four-step orchestration this class performs.
 *
 * <h2>Why {@code signup(...)} is deliberately NOT {@code @Transactional}</h2>
 * <p>An earlier version of this class wrapped the whole method in a single
 * {@code @Transactional} boundary. That is fundamentally incompatible with a
 * schema-per-tenant architecture and caused a genuine, hard-to-diagnose bug: the very first
 * SQL statement in the method — {@code credentialsStore.existsByEmail(...)}, which runs
 * against the shared <em>platform</em> schema, before the tenant even exists — causes
 * Hibernate to acquire a physical JDBC connection for the whole transaction right then, with
 * {@link TenantContext} correctly empty at that moment. That single physical connection is
 * then <strong>reused for every subsequent statement in the same transaction</strong>
 * (standard JPA/Hibernate behavior — a connection cannot switch schemas mid-transaction),
 * completely ignoring the later {@code TenantContext.set(tenant)} call below: every
 * downstream write (this class's own {@code invite()}/{@code activate()} calls, and any
 * {@code @EventListener} reacting to the onboarding-completed event) silently kept using the
 * platform connection instead of the new tenant's own schema, failing with
 * {@code Table "TENANT_USERS" not found} (or similar) despite {@link TenantContext} being
 * bound correctly in the source code.
 *
 * <p>Removing {@code @Transactional} here means each step below (platform check,
 * onboarding, tenant-user creation, credential storage) commits independently, each
 * correctly resolving its own JDBC connection via whatever {@link TenantContext} is bound
 * at the time it runs. This sacrifices cross-schema atomicity — a failure partway through
 * (e.g. {@code invite()} throwing) can leave a provisioned tenant with no owner user — but
 * that trade-off is unavoidable in this architecture: a single local JDBC transaction can
 * never legitimately span both the platform schema and a dynamically-selected tenant schema
 * without distributed/XA transactions, which are not configured here.
 *
 * <h2>Resuming a partially-failed signup</h2>
 * <p>Resuming is deliberately narrow: it is only allowed for an existing ACTIVE workspace that
 * has <strong>no active OWNER yet</strong> (i.e. onboarding completed but owner creation never
 * did). If any active owner exists, signup fails with "workspace already exists" — otherwise
 * anyone could pass an existing workspace id and be created as a new OWNER, taking the
 * workspace over. Existing active workspaces are never reopened by signup.
 */
public class DefaultSignupService implements SignupService {

    private static final Logger log = LoggerFactory.getLogger(DefaultSignupService.class);

    /** Minimum accepted password length. */
    public static final int MIN_PASSWORD_LENGTH = 8;
    /** Maximum accepted password length (guards against hashing huge inputs). */
    public static final int MAX_PASSWORD_LENGTH = 128;

    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

    private final TenantOnboardingService onboardingService;
    private final TenantRepository tenantRepository;
    private final TenantUserService tenantUserService;
    private final AccountCredentialsStore credentialsStore;
    private final PasswordEncoder passwordEncoder;

    public DefaultSignupService(TenantOnboardingService onboardingService,
                                 TenantRepository tenantRepository,
                                 TenantUserService tenantUserService,
                                 AccountCredentialsStore credentialsStore,
                                 PasswordEncoder passwordEncoder) {
        this.onboardingService = Objects.requireNonNull(onboardingService);
        this.tenantRepository = Objects.requireNonNull(tenantRepository);
        this.tenantUserService = Objects.requireNonNull(tenantUserService);
        this.credentialsStore = Objects.requireNonNull(credentialsStore);
        this.passwordEncoder = Objects.requireNonNull(passwordEncoder);
    }

    @Override
    public TenantDetails signup(SignupRequest request) {
        Objects.requireNonNull(request, "request must not be null");

        String tenantId = request.tenantId();
        if (!TenantIdentifiers.isValid(tenantId)) {
            throw new SignupException(
                    "Workspace ID must be " + TenantIdentifiers.RULE_DESCRIPTION
                            + " (e.g. 'acme-corp')");
        }
        String email = validateEmail(request.ownerEmail());
        validatePassword(request.rawPassword());

        if (Boolean.TRUE.equals(TenantContext.callInPlatformScope(
                () -> credentialsStore.existsByEmail(tenantId, email)))) {
            throw new SignupException("An account for '" + email + "' already exists in this workspace");
        }

        TenantDetails tenant = onboardOrResumeTenant(request, tenantId, email);
        String encodedPassword = passwordEncoder.encode(request.rawPassword());

        // tenantUserService.invite()/activate() write through the generic, tenant-scoped
        // Datastore (TenantAwareDataSource), which routes by TenantContext.peekTenantId() —
        // NOT by an argument passed explicitly. Signup requests commonly arrive on a route
        // that is deliberately excluded from tenant-path resolution (no tenant exists yet
        // for the filter to resolve), so TenantContext is otherwise empty here. Without
        // binding it explicitly, both calls would silently fail closed (or, before fail-closed
        // routing, fall back to the platform/bootstrap connection) instead of using the
        // tenant's own freshly-migrated schema.
        TenantContextTemplate.run(tenant, () -> {
            // Signup is, by definition, anonymous: there is no authenticated principal, and the
            // tenant has no members yet who could authorise anything. The regular
            // invite()/activate() pair is @RequiresPermission-gated, so calling it here would
            // fail with PermissionDenied for every self-service signup whenever the permissions
            // module is on the classpath. acceptInvitation(...) is the framework's deliberately
            // ungated bootstrap entry point for exactly this situation.
            //
            // The userId is derived deterministically from tenant + email rather than being a
            // random UUID, which is what keeps a retried signup (see class Javadoc) idempotent:
            // the second attempt hits the "already belongs" guard inside acceptInvitation and is
            // treated as "the owner already exists", instead of silently creating a duplicate
            // owner.
            String userId = ownerUserId(tenantId, email);
            try {
                tenantUserService.acceptInvitation(tenantId, userId, email, TenantRole.OWNER, null);
            } catch (TenantUserException tenantUserException) {
                // Only the "already belongs" case is the idempotent retry. Persistence or other
                // failures must not be swallowed — surface them.
                if (!isAlreadyMember(tenantUserException)) {
                    throw tenantUserException;
                }
                log.debug("Owner '{}' already exists for tenant '{}'; resuming signup", email, tenantId);
            }
        });

        storeCredentials(tenantId, email, encodedPassword);

        return tenant;
    }

    /**
     * Provisions a new tenant, or — if one with this exact ID already exists and is
     * {@link TenantStatus#ACTIVE} <em>and has no active OWNER</em> — resumes an earlier,
     * partially-failed signup attempt. A workspace that already has an active owner is never
     * resumed (that would be a workspace takeover); signup fails with "workspace already
     * exists".
     */
    private TenantDetails onboardOrResumeTenant(SignupRequest request, String tenantId, String email) {
        try {
            TenantOnboardingResult result = onboardingService.onboard(
                    TenantOnboardingRequest.builder(tenantId)
                            .name(request.companyName())
                            .plan(request.plan())
                            .adminEmail(email)
                            .attributes(request.attributes())
                            .build());
            result.orThrow();
            return result.tenant();
        } catch (TenantAlreadyExistsException alreadyExists) {
            TenantDetails existing = TenantContext.callInPlatformScope(
                            () -> tenantRepository.findById(tenantId))
                    .filter(candidate -> candidate.status() == TenantStatus.ACTIVE)
                    .orElseThrow(() -> new SignupException(
                            "Workspace '" + tenantId + "' already exists", alreadyExists));

            if (hasActiveOwner(existing)) {
                throw new SignupException("Workspace '" + tenantId + "' already exists", alreadyExists);
            }
            log.info("Resuming signup for existing workspace '{}' (no active owner yet)", tenantId);
            return existing;
        }
    }

    /**
     * Returns {@code true} if the workspace already has any ACTIVE member with role OWNER.
     */
    private boolean hasActiveOwner(TenantDetails tenant) {
        return TenantContextTemplate.call(tenant, () -> {
            List<TenantUser> owners = tenantUserService.findByRole(
                    tenant.tenantId(), TenantRole.OWNER, 0, 1000);
            return owners.stream().anyMatch(user -> user.getStatus() == TenantUserStatus.ACTIVE);
        });
    }

    /**
     * Stores the hashed credentials in platform scope (the credentials store is platform-schema
     * data and must route to the bootstrap pool even if a caller tenant is bound). Uses the
     * create-only SPI so a concurrent signup for the same email cannot overwrite the winner.
     */
    private void storeCredentials(String tenantId, String email, String encodedPassword) {
        boolean created;
        try {
            created = Boolean.TRUE.equals(TenantContext.callInPlatformScope(
                    () -> credentialsStore.create(tenantId, email, encodedPassword)));
        } catch (RuntimeException e) {
            if (isConstraintViolation(e)) {
                throw new SignupException(
                        "An account for '" + email + "' already exists in this workspace", e);
            }
            throw e;
        }
        if (!created) {
            throw new SignupException("An account for '" + email + "' already exists in this workspace");
        }
    }

    private static String validateEmail(String ownerEmail) {
        String trimmed = ownerEmail.trim();
        if (trimmed.isEmpty() || trimmed.length() > 254 || !EMAIL_PATTERN.matcher(trimmed).matches()) {
            throw new SignupException("A valid owner email address is required");
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }

    private static void validatePassword(String rawPassword) {
        if (rawPassword.length() < MIN_PASSWORD_LENGTH) {
            throw new SignupException(
                    "Password must be at least " + MIN_PASSWORD_LENGTH + " characters long");
        }
        if (rawPassword.length() > MAX_PASSWORD_LENGTH) {
            throw new SignupException(
                    "Password must be at most " + MAX_PASSWORD_LENGTH + " characters long");
        }
        boolean hasLetter = false;
        boolean hasDigitOrSymbol = false;
        for (int i = 0; i < rawPassword.length(); i++) {
            char c = rawPassword.charAt(i);
            if (Character.isLetter(c)) {
                hasLetter = true;
            } else if (Character.isDigit(c)
                    || (!Character.isWhitespace(c) && !Character.isLetterOrDigit(c))) {
                hasDigitOrSymbol = true;
            }
        }
        if (!hasLetter || !hasDigitOrSymbol) {
            throw new SignupException(
                    "Password must contain at least one letter and one digit or symbol");
        }
    }

    private static boolean isAlreadyMember(TenantUserException exception) {
        String message = exception.getMessage();
        return message != null && message.toLowerCase(Locale.ROOT).contains("already belongs");
    }

    private static boolean isConstraintViolation(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof SQLException sql) {
                String state = sql.getSQLState();
                if (state != null && state.startsWith("23")) {
                    return true;
                }
            }
            String simpleName = current.getClass().getSimpleName();
            if (simpleName.contains("ConstraintViolation")
                    || simpleName.contains("DataIntegrityViolation")
                    || simpleName.contains("DuplicateKey")) {
                return true;
            }
            String message = current.getMessage();
            if (message != null) {
                String lower = message.toLowerCase(Locale.ROOT);
                if (lower.contains("unique constraint") || lower.contains("primary key violation")
                        || lower.contains("duplicate key") || lower.contains("constraint violation")) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    /**
     * Derives the owner's user id deterministically from the workspace and email, so that a
     * retried signup produces the same id and is therefore recognised as a duplicate rather
     * than creating a second owner.
     */
    private static String ownerUserId(String tenantId, String email) {
        return UUID.nameUUIDFromBytes(("owner|" + tenantId + "|" + email).getBytes(StandardCharsets.UTF_8))
                .toString();
    }
}

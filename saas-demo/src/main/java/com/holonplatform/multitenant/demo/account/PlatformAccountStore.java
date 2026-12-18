package com.holonplatform.multitenant.demo.account;

import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.signup.AccountCredentialsStore;

/**
 * The demo's implementation of the framework's {@link AccountCredentialsStore} SPI, backed by the
 * platform-schema {@code demo_account} table through a Spring Data JPA repository.
 *
 * <p>The framework ships no credentials table of its own — applications differ too much in how
 * they authenticate (shared login, per-tenant login, SSO, external IdPs) — so sign-up delegates
 * storage of the already-hashed password here. This class implements the full SPI, including
 * {@link #findEncodedPassword} and {@link #updatePassword}, so password reset and password change
 * work instead of failing closed.
 *
 * <h2>Why platform scope around every call</h2>
 * <p>This store is called both with and without a tenant bound to the {@code TenantContext}:
 * sign-up saves credentials with no tenant bound, whereas invitation acceptance saves them while
 * the invitee's tenant is bound. The application has a single, tenant-aware DataSource, so the
 * only way to make the statement land in the platform schema in both cases is
 * {@link TenantContext#callInPlatformScope}: the router gives that marker precedence over a bound
 * tenant. The repository methods each start their own transaction ({@code REQUIRES_NEW}), so the
 * connection is always checked out while the marker is active — even if the caller happens to be
 * inside a tenant-bound transaction.
 */
@Component
public class PlatformAccountStore implements AccountCredentialsStore {

    private final PlatformAccountRepository repository;

    public PlatformAccountStore(PlatformAccountRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
    }

    @Override
    public boolean existsByEmail(String tenantId, String email) {
        String normalized = normalize(email);
        return inPlatformScope(() -> repository.existsByTenantIdAndEmail(tenantId, normalized));
    }

    @Override
    public void save(String tenantId, String email, String encodedPassword) {
        String normalized = normalize(email);
        if (inPlatformScope(() -> repository.updatePassword(tenantId, normalized, encodedPassword)) == 1) {
            return;
        }
        try {
            inPlatformScope(() -> repository.insertAccount(tenantId, normalized, encodedPassword, Instant.now()));
        } catch (DataIntegrityViolationException concurrentInsert) {
            // Another writer inserted the row between the update and the insert: overwrite it,
            // preserving the MERGE ("upsert") semantics this method has always had.
            inPlatformScope(() -> repository.updatePassword(tenantId, normalized, encodedPassword));
        }
    }

    /**
     * Creates credentials without overwriting an existing account, translating a duplicate-key
     * rejection into {@code false} so two concurrent signups for the same email cannot both win.
     */
    @Override
    public boolean create(String tenantId, String email, String encodedPassword) {
        String normalized = normalize(email);
        if (inPlatformScope(() -> repository.existsByTenantIdAndEmail(tenantId, normalized))) {
            return false;
        }
        try {
            inPlatformScope(() -> repository.insertAccount(tenantId, normalized, encodedPassword, Instant.now()));
            return true;
        } catch (DataIntegrityViolationException duplicate) {
            return false;
        }
    }

    @Override
    public Optional<String> findEncodedPassword(String tenantId, String email) {
        String normalized = normalize(email);
        return inPlatformScope(() -> repository.findPasswordHash(tenantId, normalized));
    }

    @Override
    public void updatePassword(String tenantId, String email, String encodedPassword) {
        String normalized = normalize(email);
        int updated = inPlatformScope(
                () -> repository.updatePassword(tenantId, normalized, encodedPassword));
        if (updated != 1) {
            // Fail closed: a reset/change that matched no account must not look successful.
            throw new IllegalStateException(
                    "No credentials exist for workspace '" + tenantId + "' and email '" + normalized + "'");
        }
    }

    /**
     * Reads the stored password hash, for the {@code UserDetailsService} to verify against.
     *
     * @return the BCrypt hash, or empty if this workspace/email pair has no account
     */
    public Optional<String> findPasswordHash(String tenantId, String email) {
        return findEncodedPassword(tenantId, email);
    }

    private static <T> T inPlatformScope(Supplier<T> action) {
        return TenantContext.callInPlatformScope(action);
    }

    /** Emails are stored and compared in a normalized form so login is case-insensitive. */
    private static String normalize(String email) {
        return email == null ? null : email.trim().toLowerCase(Locale.ROOT);
    }
}

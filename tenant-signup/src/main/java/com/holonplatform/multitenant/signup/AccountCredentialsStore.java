package com.holonplatform.multitenant.signup;

import java.util.Optional;

/**
 * SPI implemented by the consuming application to persist login credentials
 * for a newly self-registered tenant owner.
 *
 * <p>The {@code holon-saas} framework deliberately does <strong>not</strong> ship a
 * concrete login-credentials table: every application has different requirements
 * (shared vs. per-tenant login, SSO, external identity providers, ...). Instead,
 * {@link SignupService} delegates storage of the (already-hashed) password to this
 * single-method SPI, so an implementing application only has to provide a thin
 * adapter around its own user/account table — typically a one-line wrapper around a
 * Spring Data repository:
 *
 * <pre>{@code
 * @Component
 * public class PlatformAccountCredentialsStore implements AccountCredentialsStore {
 *
 *     private final PlatformAccountRepository repository;
 *
 *     public PlatformAccountCredentialsStore(PlatformAccountRepository repository) {
 *         this.repository = repository;
 *     }
 *
 *     @Override
 *     public boolean existsByEmail(String tenantId, String email) {
 *         return repository.existsByTenantIdAndEmailIgnoreCase(tenantId, email);
 *     }
 *
 *     @Override
 *     public void save(String tenantId, String email, String encodedPassword) {
 *         repository.save(new PlatformAccount(tenantId, email, encodedPassword));
 *     }
 * }
 * }</pre>
 *
 * <p>Once this bean (and a {@code PasswordEncoder} bean, typically already required
 * for Spring Security) are present, {@link SignupService} auto-configures itself —
 * no further wiring is required to enable the sign-up flow.
 *
 * <p>Password reset and password change additionally use the additive default methods
 * {@link #findEncodedPassword(String, String)} and
 * {@link #updatePassword(String, String, String)}. Implementations that want to support those
 * flows must override both; the framework never owns the credentials table itself.
 */
public interface AccountCredentialsStore {

    /**
     * Returns {@code true} if login credentials already exist for the given
     * tenant/email pair.
     *
     * @param tenantId tenant (workspace) identifier; must not be null
     * @param email    account email; must not be null
     * @return {@code true} if an account already exists
     */
    boolean existsByEmail(String tenantId, String email);

    /**
     * Persists the (already BCrypt/PasswordEncoder-hashed) password for a new account.
     * Implementations must never receive or log the raw password — {@link SignupService}
     * hashes it before calling this method.
     *
     * @param tenantId        tenant (workspace) identifier; must not be null
     * @param email           account email; must not be null
     * @param encodedPassword hashed password, ready to persist; must not be null
     */
    void save(String tenantId, String email, String encodedPassword);

    /**
     * Atomically creates credentials for the tenant/email pair, returning {@code false} when an
     * account already exists instead of overwriting it.
     *
     * <p>Implementations backed by a unique constraint should override this and translate the
     * constraint violation into {@code false}, so two concurrent signups for the same email
     * cannot both succeed. The default implementation falls back to
     * {@link #existsByEmail(String, String)} + {@link #save(String, String, String)} for
     * backward compatibility (best effort, not atomic).
     *
     * <p><strong>Transactional implementations must override this method.</strong> The default
     * body calls {@code save(...)} on {@code this}, which is a self-invocation: when the bean is
     * Spring-proxied, the proxy is bypassed and an {@code @Transactional} annotation on
     * {@code save(...)} is silently ignored, so a JPA {@code persist} fails with
     * {@code TransactionRequiredException}. Put the annotation on the {@code create(...)} override
     * instead — that is the method the framework calls through the proxy.
     *
     * @return {@code true} if the credentials were created, {@code false} if they already existed
     */
    default boolean create(String tenantId, String email, String encodedPassword) {
        if (existsByEmail(tenantId, email)) {
            return false;
        }
        save(tenantId, email, encodedPassword);
        return true;
    }

    /**
     * Returns the currently stored, already-hashed password for the given tenant/email pair.
     *
     * <p>Used by
     * {@link com.holonplatform.multitenant.signup.password.PasswordResetService} to verify the
     * current password on password change, to reject reusing the same password on reset, and to
     * check whether an account exists without disclosing that fact to callers.
     *
     * <p>The default implementation returns {@link Optional#empty()}, which is the fail-closed
     * answer: without an override, password reset/change cannot find an account and therefore
     * refuses to proceed. Implementations backed by their own account table should override this
     * method and return the persisted {@code encodedPassword}.
     *
     * @param tenantId tenant (workspace) identifier; must not be null
     * @param email    account email; must not be null
     * @return the stored encoded password, or empty if no credentials exist for this pair or the
     *         implementation has not overridden the method
     */
    default Optional<String> findEncodedPassword(String tenantId, String email) {
        return Optional.empty();
    }

    /**
     * Replaces the stored encoded password for an existing account.
     *
     * <p>Used by
     * {@link com.holonplatform.multitenant.signup.password.PasswordResetService} after a
     * confirmed reset or an authenticated password change. Implementations must persist the
     * already-hashed value as-is and never log it.
     *
     * <p>The default implementation throws {@link UnsupportedOperationException}: silently
     * returning would make a password reset appear to succeed while the old password still works.
     * Applications that enable password reset/change must override this method.
     *
     * @param tenantId        tenant (workspace) identifier; must not be null
     * @param email           account email; must not be null
     * @param encodedPassword the new hashed password; must not be null
     * @throws UnsupportedOperationException if the implementation does not support updating
     *                                       credentials
     */
    default void updatePassword(String tenantId, String email, String encodedPassword) {
        throw new UnsupportedOperationException(
                "AccountCredentialsStore.updatePassword is not implemented; override it to persist the new encoded password");
    }
}


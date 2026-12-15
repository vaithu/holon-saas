package com.holonplatform.multitenant.signup.internal;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.core.datastore.beans.BeanDatastoreHelper;
import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.multitenant.config.TenantCoreBeanPropertyFix;
import com.holonplatform.multitenant.signup.password.PasswordResetToken;
import com.holonplatform.multitenant.signup.password.PasswordResetTokenProperties;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Tenant-aware Datastore helper for {@link PasswordResetToken}.
 *
 * <p>Each public mutation is transactional on its own so the calling
 * {@code DefaultPasswordResetService} can interleave platform-scope credential updates
 * ({@code TenantContext.callInPlatformScope}) between token reads and writes without ever
 * holding a tenant-schema JDBC connection across a platform-schema statement. See the
 * "platform write inside a tenant transaction" pitfall documented in the root plan.
 *
 * <p>Registered explicitly as a {@code @Bean} by
 * {@link com.holonplatform.multitenant.signup.config.SignupAutoConfiguration}.
 */
public class PasswordResetTokenStore {

    private final BeanDatastoreHelper<PasswordResetToken> helper;

    public PasswordResetTokenStore(Datastore datastore) {
        // Must run before BeanDatastoreHelper.of introspects the entity (Holon caches each
        // class's PropertySet on first use).
        TenantCoreBeanPropertyFix.ensureRegistered();
        this.helper = BeanDatastoreHelper.of(datastore, PasswordResetToken.class);
    }

    /** Looks up a token by the stored SHA-256 hash (never by the raw token). */
    @Transactional(readOnly = true)
    public Optional<PasswordResetToken> findByHash(String tokenHash) {
        Objects.requireNonNull(tokenHash, "tokenHash must not be null");
        return helper.findTop(1,
                QueryFilter.eq(PasswordResetTokenProperties.TOKEN_HASH, tokenHash))
                .findFirst();
    }

    /** Returns every token ever issued for a tenant+email pair, newest first. */
    @Transactional(readOnly = true)
    public List<PasswordResetToken> findByTenantAndEmail(String tenantId, String email) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        String normalized = email == null ? null : email.trim().toLowerCase(Locale.ROOT);
        return helper.findAll(
                QueryFilter.eq(PasswordResetTokenProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(PasswordResetTokenProperties.EMAIL, normalized)),
                PasswordResetTokenProperties.CREATED_AT.desc()
        ).toList();
    }

    @Transactional
    public void save(PasswordResetToken token) {
        Objects.requireNonNull(token, "token must not be null");
        helper.save(token);
    }

    /**
     * Persists a newly issued token and invalidates every older outstanding token for the same
     * tenant+email in one transaction, enforcing "single outstanding reset token".
     */
    @Transactional
    public void replaceActiveToken(PasswordResetToken newToken) {
        Objects.requireNonNull(newToken, "newToken must not be null");
        Instant now = newToken.getCreatedAt();
        for (PasswordResetToken existing : findByTenantAndEmail(newToken.getTenantId(), newToken.getEmail())) {
            if (existing.getUsedAt() == null && existing.getInvalidatedAt() == null) {
                existing.setInvalidatedAt(now);
                helper.save(existing);
            }
        }
        helper.save(newToken);
    }

    /**
     * Atomically marks the token as used and invalidates its outstanding siblings.
     *
     * @return {@code true} if this call was the one that consumed the token, {@code false} if it
     *         was already used/invalidated (or does not exist) — the caller must fail closed
     */
    @Transactional
    public boolean consume(String tokenHash, Instant now) {
        Objects.requireNonNull(tokenHash, "tokenHash must not be null");
        Objects.requireNonNull(now, "now must not be null");
        Optional<PasswordResetToken> found = findByHash(tokenHash);
        if (found.isEmpty()) {
            return false;
        }
        PasswordResetToken token = found.get();
        if (token.getUsedAt() != null || token.getInvalidatedAt() != null) {
            return false;
        }
        token.setUsedAt(now);
        helper.save(token);
        for (PasswordResetToken sibling : findByTenantAndEmail(token.getTenantId(), token.getEmail())) {
            if (!tokenHash.equals(sibling.getTokenHash())
                    && sibling.getUsedAt() == null
                    && sibling.getInvalidatedAt() == null) {
                sibling.setInvalidatedAt(now);
                helper.save(sibling);
            }
        }
        return true;
    }
}

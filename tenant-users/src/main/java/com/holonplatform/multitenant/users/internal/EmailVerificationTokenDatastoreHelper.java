package com.holonplatform.multitenant.users.internal;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.core.datastore.beans.BeanDatastoreHelper;
import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.multitenant.config.TenantCoreBeanPropertyFix;
import com.holonplatform.multitenant.users.EmailVerificationToken;
import com.holonplatform.multitenant.users.EmailVerificationTokenProperties;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Holon Datastore-based helper for {@link EmailVerificationToken} persistence.
 *
 * <p>Registered explicitly as a {@code @Bean} by
 * {@link com.holonplatform.multitenant.users.config.TenantUserAutoConfiguration} rather than
 * component-scanned (internal package outside any consuming application's base package).
 */
public class EmailVerificationTokenDatastoreHelper {

    private final BeanDatastoreHelper<EmailVerificationToken> helper;

    public EmailVerificationTokenDatastoreHelper(Datastore datastore) {
        // Register the exclusion rule before Holon caches this entity's PropertySet on first use.
        TenantCoreBeanPropertyFix.ensureRegistered();
        this.helper = BeanDatastoreHelper.of(datastore, EmailVerificationToken.class);
    }

    /** Looks up a token by the stored SHA-256 hash (never by the raw token). */
    @Transactional(readOnly = true)
    public Optional<EmailVerificationToken> findByHash(String tokenHash) {
        Objects.requireNonNull(tokenHash, "tokenHash must not be null");
        return helper.findTop(1,
                QueryFilter.eq(EmailVerificationTokenProperties.TOKEN_HASH, tokenHash))
                .findFirst();
    }

    /** Returns every token ever issued for a tenant+email pair, newest first. */
    @Transactional(readOnly = true)
    public List<EmailVerificationToken> findByTenantAndEmail(String tenantId, String email) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        String normalized = email == null ? null : email.trim().toLowerCase(Locale.ROOT);
        return helper.findAll(
                QueryFilter.eq(EmailVerificationTokenProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(EmailVerificationTokenProperties.EMAIL, normalized)),
                EmailVerificationTokenProperties.CREATED_AT.desc()
        ).toList();
    }

    @Transactional
    public void save(EmailVerificationToken token) {
        Objects.requireNonNull(token, "token must not be null");
        helper.save(token);
    }

    /**
     * Persists a newly issued token and invalidates every older outstanding token for the same
     * tenant+email in one transaction, enforcing "single outstanding verification token".
     */
    @Transactional
    public void replaceActiveToken(EmailVerificationToken newToken) {
        Objects.requireNonNull(newToken, "newToken must not be null");
        Instant now = newToken.getCreatedAt();
        for (EmailVerificationToken existing : findByTenantAndEmail(newToken.getTenantId(), newToken.getEmail())) {
            if (existing.getUsedAt() == null && existing.getInvalidatedAt() == null) {
                existing.setInvalidatedAt(now);
                helper.save(existing);
            }
        }
        helper.save(newToken);
    }

    /**
     * Marks the token as used and invalidates its outstanding siblings.
     *
     * @return {@code true} if this call consumed the token, {@code false} if it was already
     *         used/invalidated or does not exist — the caller must fail closed
     */
    @Transactional
    public boolean consume(String tokenHash, Instant now) {
        Objects.requireNonNull(tokenHash, "tokenHash must not be null");
        Objects.requireNonNull(now, "now must not be null");
        Optional<EmailVerificationToken> found = findByHash(tokenHash);
        if (found.isEmpty()) {
            return false;
        }
        EmailVerificationToken token = found.get();
        if (token.getUsedAt() != null || token.getInvalidatedAt() != null) {
            return false;
        }
        token.setUsedAt(now);
        helper.save(token);
        for (EmailVerificationToken sibling : findByTenantAndEmail(token.getTenantId(), token.getEmail())) {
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

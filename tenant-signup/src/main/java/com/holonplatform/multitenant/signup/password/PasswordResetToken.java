package com.holonplatform.multitenant.signup.password;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.Duration;
import java.util.Objects;

/**
 * JPA entity for an issued password-reset token.
 *
 * <p><strong>Token storage:</strong> the {@code tokenHash} primary key stores the SHA-256 hex
 * digest of the token, never the raw token. The raw token is returned only once from
 * {@link PasswordResetService#requestReset(String, String)} and handed to the
 * {@link PasswordResetSender}; it is never persisted or logged.
 *
 * <p>A token is usable while {@code usedAt == null}, {@code invalidatedAt == null} and
 * {@code expiresAt} is in the future. Issuing a new token or confirming one invalidates every
 * other outstanding token for the same tenant+email, so at most one reset token is live at a time.
 */
@Entity(name = "passwordresettoken")
@Table(name = "tenant_password_reset", indexes = {
        @Index(name = "idx_tenant_password_reset_tenant", columnList = "tenant_id"),
        @Index(name = "idx_tenant_password_reset_email", columnList = "tenant_id, email")
})
public class PasswordResetToken {

    /** SHA-256 hex digest of the raw token (primary key). Never the raw token. */
    @Id
    @Column(name = "token_hash", nullable = false, length = 64)
    private String tokenHash;

    @Column(name = "tenant_id", nullable = false, length = 255)
    private String tenantId;

    @Column(nullable = false, length = 255)
    private String email;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    /** Set when the token was successfully redeemed. */
    @Column(name = "used_at")
    private Instant usedAt;

    /** Set when a newer token superseded this one (or a sibling token was redeemed). */
    @Column(name = "invalidated_at")
    private Instant invalidatedAt;

    /**
     * Public no-arg constructor required by JPA and by Holon's JPA Datastore
     * ({@code JpaSave} instantiates entities reflectively).
     */
    public PasswordResetToken() {
    }

    public PasswordResetToken(String tokenHash, String tenantId, String email,
            Instant createdAt, Instant expiresAt) {
        this.tokenHash = Objects.requireNonNull(tokenHash, "tokenHash must not be null");
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
        this.email = Objects.requireNonNull(email, "email must not be null");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
        this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt must not be null");
    }

    /**
     * Convenience factory used by the service: creates a token row whose expiry is
     * {@code createdAt + ttl}.
     */
    public static PasswordResetToken issue(String tokenHash, String tenantId, String email,
            Instant createdAt, Duration ttl) {
        Objects.requireNonNull(ttl, "ttl must not be null");
        return new PasswordResetToken(tokenHash, tenantId, email, createdAt, createdAt.plus(ttl));
    }

    // ── JavaBean accessors (JPA + Holon BeanDatastoreHelper) ──────────────────

    public String getTokenHash() {
        return tokenHash;
    }

    public void setTokenHash(String tokenHash) {
        this.tokenHash = tokenHash;
    }

    public String getTenantId() {
        return tenantId;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(Instant expiresAt) {
        this.expiresAt = expiresAt;
    }

    public Instant getUsedAt() {
        return usedAt;
    }

    public void setUsedAt(Instant usedAt) {
        this.usedAt = usedAt;
    }

    public Instant getInvalidatedAt() {
        return invalidatedAt;
    }

    public void setInvalidatedAt(Instant invalidatedAt) {
        this.invalidatedAt = invalidatedAt;
    }
}

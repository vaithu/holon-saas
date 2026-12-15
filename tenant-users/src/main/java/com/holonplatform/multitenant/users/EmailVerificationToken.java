package com.holonplatform.multitenant.users;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * JPA entity for an issued email-verification token.
 *
 * <p><strong>Token storage:</strong> the {@code tokenHash} primary key stores the SHA-256 hex
 * digest of the token, never the raw token. The raw token is returned only once from
 * {@link EmailVerificationService#requestVerification(String, String)} and handed to the
 * {@link EmailVerificationSender}; it is never persisted or logged.
 *
 * <p>Issuing a new token invalidates older outstanding tokens for the same tenant+email;
 * confirming one marks it used and invalidates siblings.
 */
@Entity(name = "emailverificationtoken")
@Table(name = "tenant_email_verification", indexes = {
        @Index(name = "idx_tenant_email_verification_tenant", columnList = "tenant_id"),
        @Index(name = "idx_tenant_email_verification_email", columnList = "tenant_id, email")
})
public class EmailVerificationToken {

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
    public EmailVerificationToken() {
    }

    public EmailVerificationToken(String tokenHash, String tenantId, String email,
            Instant createdAt, Instant expiresAt) {
        this.tokenHash = Objects.requireNonNull(tokenHash, "tokenHash must not be null");
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
        this.email = Objects.requireNonNull(email, "email must not be null");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
        this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt must not be null");
    }

    /** Creates a token row whose expiry is {@code createdAt + ttl}. */
    public static EmailVerificationToken issue(String tokenHash, String tenantId, String email,
            Instant createdAt, Duration ttl) {
        Objects.requireNonNull(ttl, "ttl must not be null");
        return new EmailVerificationToken(tokenHash, tenantId, email, createdAt, createdAt.plus(ttl));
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

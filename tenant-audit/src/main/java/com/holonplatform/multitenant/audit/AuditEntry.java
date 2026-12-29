package com.holonplatform.multitenant.audit;

import com.holonplatform.multitenant.PlatformSchema;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.Objects;

/**
 * JPA entity representing a single entry in the tenant audit log.
 *
 * <h2>Fields</h2>
 * <ul>
 *   <li>{@link #tenantId} — the tenant this event belongs to</li>
 *   <li>{@link #action} — what happened</li>
 *   <li>{@link #actor} — who triggered the event (user id, email, or {@code "system"})</li>
 *   <li>{@link #resourceType} — the type of entity affected (e.g. {@code "Tenant"}, {@code "User"}); may be null</li>
 *   <li>{@link #resourceId} — the ID of the affected entity; may be null</li>
 *   <li>{@link #description} — human-readable summary; defaults to {@link AuditAction#getDescription()}</li>
 *   <li>{@link #ipAddress} — originating IP; may be null (e.g. for background jobs)</li>
 *   <li>{@link #severity} — {@link AuditSeverity} classification</li>
 *   <li>{@link #createdAt} — UTC timestamp; always set by the service implementation</li>
 * </ul>
 *
 * <h2>Usage</h2>
 * <pre>{@code
 * AuditEntry entry = AuditEntry.builder("acme", AuditAction.PLAN_CHANGED)
 *     .actor("admin@acme.com")
 *     .resourceType("Tenant")
 *     .resourceId("acme")
 *     .description("Plan upgraded from FREE to PROFESSIONAL")
 *     .severity(AuditSeverity.WARNING)
 *     .build();
 * }</pre>
 *
 * <h2>Immutability</h2>
 * <p>An audit trail is only worth keeping if its rows cannot be rewritten. Every setter on
 * this class therefore refuses to run once the instance has been written to, or read from,
 * the database: {@link #id} is the sole mutable-in-flight field, and an instance becomes
 * immutable as soon as JPA signals {@link PostLoad}, {@link PostPersist} or
 * {@link PostUpdate} for it. Attempts to change a persisted entry throw
 * {@link UnsupportedOperationException}; a JPA {@link PreUpdate} callback additionally
 * refuses any ORM-level <em>UPDATE</em> of an audit row with an
 * {@link IllegalStateException}.
 *
 * <p>The setters themselves are kept (public, JavaBean-shaped) on purpose: Holon's
 * {@code BeanDatastore} maps a bean instance onto a freshly constructed JPA entity through
 * the bean property set, so an entity without writable properties cannot be inserted at
 * all. The guard is therefore a write-once, not a compile-time lock — a newly built or
 * freshly deserialised instance is writable, a stored one is not.
 *
 * <p>The only supported way to remove audit rows is
 * {@link TenantAuditService#deleteAll(String)} (GDPR erasure, gated on the {@code ADMIN}
 * permission), which issues a bulk {@code DELETE} and therefore deliberately bypasses the
 * per-row {@link PreRemove}/{@link PreUpdate} callbacks.
 *
 * <h2>Indexes</h2>
 * <p>The declared indexes are created by Hibernate when the schema is generated from the
 * entities. This framework normally creates the table from its bundled platform migration instead
 * (see {@code V2__platform_operator_tables.sql} in {@code tenant-core}, on
 * {@code classpath:db/platform-migration}): audit rows are operator data, held once for every
 * tenant in the platform schema rather than once per tenant schema. That script owns the DDL for
 * {@code audit_entries} and must declare the same index list, including
 * {@code CREATE INDEX IF NOT EXISTS idx_tenant_severity ON audit_entries (tenant_id, severity)}.
 */
@Entity(name = "auditentry")
@Table(name = "audit_entries", schema = PlatformSchema.MARKER, indexes = {
    @Index(name = "idx_tenant_created", columnList = "tenant_id, created_at"),
    @Index(name = "idx_tenant_action", columnList = "tenant_id, action"),
    @Index(name = "idx_tenant_severity", columnList = "tenant_id, severity")
})
public class AuditEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /**
     * Named explicitly, like every other multi-word column on this entity and on the other
     * framework entities (see {@code TenantUser}). The bundled platform migration creates
     * {@code tenant_id} / {@code created_at}, and the {@code @Table} indexes below name them that
     * way too — an implicit name only matches the migration when the persistence provider happens
     * to apply a camelCase-to-underscore physical naming strategy, which the Holon JPA
     * EntityManagerFactory does not. Relying on it made every audit insert target columns that do
     * not exist, and because {@code AuditAspect} logs and swallows the failure, that was silent.
     */
    @Column(name = "tenant_id", nullable = false)
    private String tenantId;

    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    private AuditAction action;

    @Column(nullable = false, length = 255)
    private String actor;

    @Column(name = "resource_type", length = 100)
    private String resourceType;

    @Column(name = "resource_id", length = 255)
    private String resourceId;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(name = "ip_address", length = 100)
    private String ipAddress;

    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    private AuditSeverity severity;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    /**
     * Hash of the preceding entry in this tenant's chain ({@link AuditHashChain#GENESIS} for the
     * first chained entry). Nullable: rows written before hash-chaining was introduced have no
     * value, and the verification API reports them as unverified rather than pretending they
     * were chained.
     */
    @Column(name = "previous_hash", length = 64)
    private String previousHash;

    /**
     * SHA-256 over this entry's canonical fields plus {@link #previousHash}. Computed by the
     * service before the row is inserted; {@link AuditHashChain#matches(AuditEntry)} recomputes
     * it to prove the row was not edited after the fact.
     */
    @Column(name = "entry_hash", length = 64)
    private String entryHash;

    /**
     * Write-once guard. {@code transient} (both to JPA and to Java serialization) — it is
     * set by the JPA lifecycle callbacks below and never persisted.
     */
    private transient boolean immutable;

    // ── Constructors ───────────────────────────────────────────────────────────

    public AuditEntry() {
        // JPA default constructor
    }

    public AuditEntry(String tenantId, AuditAction action, String actor, String resourceType,
                      String resourceId, String description, String ipAddress,
                      AuditSeverity severity, Instant createdAt) {
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
        this.action = Objects.requireNonNull(action, "action must not be null");
        this.actor = actor != null ? actor : "system";
        this.resourceType = resourceType;
        this.resourceId = resourceId;
        this.description = description != null ? description : action.getDescription();
        this.ipAddress = ipAddress;
        this.severity = Objects.requireNonNull(severity, "severity must not be null");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
    }

    // ── Getters ────────────────────────────────────────────────────────────────

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        requireMutable("id");
        this.id = id;
    }

    public String getTenantId() {
        return tenantId;
    }

    public void setTenantId(String tenantId) {
        requireMutable("tenantId");
        this.tenantId = tenantId;
    }

    public AuditAction getAction() {
        return action;
    }

    public void setAction(AuditAction action) {
        requireMutable("action");
        this.action = action;
    }

    public String getActor() {
        return actor;
    }

    public void setActor(String actor) {
        requireMutable("actor");
        this.actor = actor;
    }

    public String getResourceType() {
        return resourceType;
    }

    public void setResourceType(String resourceType) {
        requireMutable("resourceType");
        this.resourceType = resourceType;
    }

    public String getResourceId() {
        return resourceId;
    }

    public void setResourceId(String resourceId) {
        requireMutable("resourceId");
        this.resourceId = resourceId;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        requireMutable("description");
        this.description = description;
    }

    public String getIpAddress() {
        return ipAddress;
    }

    public void setIpAddress(String ipAddress) {
        requireMutable("ipAddress");
        this.ipAddress = ipAddress;
    }

    public AuditSeverity getSeverity() {
        return severity;
    }

    public void setSeverity(AuditSeverity severity) {
        requireMutable("severity");
        this.severity = severity;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        requireMutable("createdAt");
        this.createdAt = createdAt;
    }

    public String getPreviousHash() {
        return previousHash;
    }

    public void setPreviousHash(String previousHash) {
        requireMutable("previousHash");
        this.previousHash = previousHash;
    }

    public String getEntryHash() {
        return entryHash;
    }

    public void setEntryHash(String entryHash) {
        requireMutable("entryHash");
        this.entryHash = entryHash;
    }

    // ── Immutability ───────────────────────────────────────────────────────────

    /**
     * Marks this instance as immutable. Invoked by JPA once the instance has been loaded from
     * or written to the database.
     */
    @PostLoad
    @PostPersist
    void markImmutable() {
        this.immutable = true;
    }

    /** JPA lifecycle guard — an audit row is never updated in place. */
    @PreUpdate
    void refuseUpdate() {
        throw new IllegalStateException(
                "Audit entries are immutable and cannot be updated: " + describe());
    }

    /** JPA lifecycle guard — audit rows are only removed through a bulk erasure. */
    @PreRemove
    void refuseRemove() {
        throw new IllegalStateException(
                "Audit entries cannot be deleted individually; use TenantAuditService.deleteAll: "
                        + describe());
    }

    private void requireMutable(String property) {
        if (this.immutable) {
            throw new UnsupportedOperationException(
                    "Audit entry is immutable after creation; cannot change '" + property + "' on "
                            + describe());
        }
    }

    private String describe() {
        return "auditentry[id=" + id + ", tenantId=" + tenantId + ", action=" + action + "]";
    }

    // ── Record-style accessors ───────────────────────────────────────────────
    // Convenience aliases for the getters above, for callers that prefer the
    // concise record-style accessor naming convention.

    public String tenantId() {
        return getTenantId();
    }

    public AuditAction action() {
        return getAction();
    }

    public String actor() {
        return getActor();
    }

    public String description() {
        return getDescription();
    }


    // ── Builder ────────────────────────────────────────────────────────────────

    public static Builder builder(String tenantId, AuditAction action) {
        return new Builder(tenantId, action);
    }

    public static final class Builder {

        private final String      tenantId;
        private final AuditAction action;
        private String        actor;
        private String        resourceType;
        private String        resourceId;
        private String        description;
        private String        ipAddress;
        private AuditSeverity severity = AuditSeverity.INFO;

        private Builder(String tenantId, AuditAction action) {
            this.tenantId = tenantId;
            this.action   = action;
        }

        public Builder actor(String actor)             { this.actor        = actor;        return this; }
        public Builder resourceType(String type)       { this.resourceType = type;         return this; }
        public Builder resourceId(String id)           { this.resourceId   = id;           return this; }
        public Builder description(String description) { this.description  = description;  return this; }
        public Builder ipAddress(String ip)            { this.ipAddress    = ip;           return this; }
        public Builder severity(AuditSeverity severity){ this.severity     = severity;     return this; }

        public AuditEntry build() {
            return new AuditEntry(tenantId, action, actor, resourceType,
                    resourceId, description, ipAddress, severity, Instant.now());
        }
    }
}


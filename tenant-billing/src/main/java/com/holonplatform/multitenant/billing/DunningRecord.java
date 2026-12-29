package com.holonplatform.multitenant.billing;

import com.holonplatform.multitenant.PlatformSchema;
import com.holonplatform.multitenant.billing.dunning.DunningState;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Objects;

/**
 * JPA entity holding the single dunning case for a tenant.
 *
 * <p>One row per tenant (the tenant id is the primary key): the subscription is per tenant, so
 * at most one unpaid-collection process can be in flight for it. If a second invoice fails while
 * a case is open, the case adopts the latest invoice id but does not reset the retry schedule —
 * restarting attempts on every failed invoice would let a tenant with two unpaid invoices stay
 * in grace indefinitely.
 *
 * <p>{@code nextActionAt} is overloaded deliberately: while {@link DunningState#RETRYING} it is
 * the next retry time, while {@link DunningState#GRACE} it equals {@code graceEndsAt}. Keeping a
 * single non-null timestamp avoids nullable-column CAS updates in the datastore helper.
 */
// The entity name is the one Holon's bean datastore derives from the class (the simple name,
// lower-cased). A custom name is not honoured on that path: every BeanDatastoreHelper query on
// this entity then fails at runtime with "Could not resolve root entity", because Hibernate only
// knows the entity under the name declared here. The table keeps its tenant_billing_ prefix, which
// is what keeps it out of a consuming application's way.
@Entity(name = "dunningrecord")
@Table(name = "tenant_billing_dunning", schema = PlatformSchema.MARKER, indexes = {
        @Index(name = "idx_tenant_billing_dunning_state", columnList = "STATE, NEXT_ACTION_AT")
})
public class DunningRecord {

    @Id
    @Column(name = "TENANT_ID", nullable = false, length = 100)
    private String tenantId;

    @Column(name = "INVOICE_ID", length = 100)
    private String invoiceId;

    @Enumerated(EnumType.STRING)
    @Column(name = "STATE", nullable = false, length = 50)
    private DunningState state;

    /** Number of failed payment attempts so far, including the initial failure. */
    @Column(name = "ATTEMPTS", nullable = false)
    private int attempts;

    @Column(name = "NEXT_ACTION_AT")
    private Instant nextActionAt;

    @Column(name = "GRACE_ENDS_AT")
    private Instant graceEndsAt;

    @Column(name = "STARTED_AT", nullable = false)
    private Instant startedAt;

    @Column(name = "UPDATED_AT", nullable = false)
    private Instant updatedAt;

    @Column(name = "SUSPENDED_AT")
    private Instant suspendedAt;

    @Column(name = "RESOLVED_AT")
    private Instant resolvedAt;

    @Column(name = "LAST_FAILURE_REASON", length = 255)
    private String lastFailureReason;

    /** JPA-required no-arg constructor (must be public — see {@link Subscription}'s Javadoc). */
    public DunningRecord() {
    }

    public DunningRecord(String tenantId, String invoiceId, DunningState state, int attempts,
            Instant nextActionAt, Instant graceEndsAt, Instant startedAt, Instant updatedAt,
            Instant suspendedAt, Instant resolvedAt, String lastFailureReason) {
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
        this.invoiceId = invoiceId;
        this.state = Objects.requireNonNull(state, "state must not be null");
        this.attempts = attempts;
        this.nextActionAt = nextActionAt;
        this.graceEndsAt = graceEndsAt;
        this.startedAt = Objects.requireNonNull(startedAt, "startedAt must not be null");
        this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        this.suspendedAt = suspendedAt;
        this.resolvedAt = resolvedAt;
        this.lastFailureReason = lastFailureReason;
    }

    // ── Record-style accessors ────────────────────────────────────────────────

    public String tenantId() { return tenantId; }
    public String invoiceId() { return invoiceId; }
    public DunningState state() { return state; }
    public int attempts() { return attempts; }
    public Instant nextActionAt() { return nextActionAt; }
    public Instant graceEndsAt() { return graceEndsAt; }
    public Instant startedAt() { return startedAt; }
    public Instant updatedAt() { return updatedAt; }
    public Instant suspendedAt() { return suspendedAt; }
    public Instant resolvedAt() { return resolvedAt; }
    public String lastFailureReason() { return lastFailureReason; }

    public String getTenantId() { return tenantId; }
    public void setTenantId(String tenantId) { this.tenantId = tenantId; }

    public String getInvoiceId() { return invoiceId; }
    public void setInvoiceId(String invoiceId) { this.invoiceId = invoiceId; }

    public DunningState getState() { return state; }
    public void setState(DunningState state) { this.state = state; }

    public int getAttempts() { return attempts; }
    public void setAttempts(int attempts) { this.attempts = attempts; }

    public Instant getNextActionAt() { return nextActionAt; }
    public void setNextActionAt(Instant nextActionAt) { this.nextActionAt = nextActionAt; }

    public Instant getGraceEndsAt() { return graceEndsAt; }
    public void setGraceEndsAt(Instant graceEndsAt) { this.graceEndsAt = graceEndsAt; }

    public Instant getStartedAt() { return startedAt; }
    public void setStartedAt(Instant startedAt) { this.startedAt = startedAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }

    public Instant getSuspendedAt() { return suspendedAt; }
    public void setSuspendedAt(Instant suspendedAt) { this.suspendedAt = suspendedAt; }

    public Instant getResolvedAt() { return resolvedAt; }
    public void setResolvedAt(Instant resolvedAt) { this.resolvedAt = resolvedAt; }

    public String getLastFailureReason() { return lastFailureReason; }
    public void setLastFailureReason(String lastFailureReason) { this.lastFailureReason = lastFailureReason; }

    // ── Copy helpers ──────────────────────────────────────────────────────────

    public DunningRecord withInvoiceId(String newInvoiceId, Instant when) {
        return new DunningRecord(tenantId, newInvoiceId, state, attempts, nextActionAt, graceEndsAt,
                startedAt, when, suspendedAt, resolvedAt, lastFailureReason);
    }

    public DunningRecord withRetry(int newAttempts, Instant newNextActionAt, String reason, Instant when) {
        return new DunningRecord(tenantId, invoiceId, state, newAttempts, newNextActionAt, graceEndsAt,
                startedAt, when, suspendedAt, resolvedAt, reason);
    }

    public DunningRecord withGrace(int newAttempts, Instant newGraceEndsAt, String reason, Instant when) {
        return new DunningRecord(tenantId, invoiceId, DunningState.GRACE, newAttempts, newGraceEndsAt,
                newGraceEndsAt, startedAt, when, suspendedAt, resolvedAt, reason);
    }

    public DunningRecord withSuspended(Instant when) {
        return new DunningRecord(tenantId, invoiceId, DunningState.SUSPENDED, attempts, nextActionAt,
                graceEndsAt, startedAt, when, when, resolvedAt, lastFailureReason);
    }

    public DunningRecord withResolved(Instant when) {
        return new DunningRecord(tenantId, invoiceId, DunningState.RECOVERED, attempts, nextActionAt,
                graceEndsAt, startedAt, when, suspendedAt, when, lastFailureReason);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof DunningRecord other)) return false;
        return attempts == other.attempts
                && Objects.equals(tenantId, other.tenantId)
                && Objects.equals(invoiceId, other.invoiceId)
                && state == other.state
                && Objects.equals(nextActionAt, other.nextActionAt)
                && Objects.equals(graceEndsAt, other.graceEndsAt)
                && Objects.equals(startedAt, other.startedAt)
                && Objects.equals(updatedAt, other.updatedAt)
                && Objects.equals(suspendedAt, other.suspendedAt)
                && Objects.equals(resolvedAt, other.resolvedAt)
                && Objects.equals(lastFailureReason, other.lastFailureReason);
    }

    @Override
    public int hashCode() {
        return Objects.hash(tenantId, invoiceId, state, attempts, nextActionAt, graceEndsAt, startedAt,
                updatedAt, suspendedAt, resolvedAt, lastFailureReason);
    }

    @Override
    public String toString() {
        return "DunningRecord[tenantId=" + tenantId + ", invoiceId=" + invoiceId + ", state=" + state
                + ", attempts=" + attempts + ", nextActionAt=" + nextActionAt + "]";
    }
}

package com.holonplatform.multitenant.billing;

import jakarta.persistence.IdClass;
import com.holonplatform.multitenant.PlatformSchema;
import com.holonplatform.multitenant.TenantPlan;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * JPA entity holding a plan upgrade that was bought through the checkout: the invoice that pays
 * for it, the plan it moves from and to, and whether the plan has been switched yet.
 *
 * <h2>Why the pending upgrade is a row</h2>
 * <p>The upgrade must not be inferred from the invoice's external reference or from a naming
 * convention: the plan change happens in another transaction, after the payment is verified, and
 * something has to remember what was bought in between. This row is that memory. It is keyed by
 * the invoice id, so an invoice can carry at most one upgrade and a replayed payment confirmation
 * finds the same row.
 *
 * <h2>What it does not do</h2>
 * <p>It does not change the plan. {@code TenantBillingService.changePlan} does, and its
 * after-commit {@code TenantPlanChangedEvent} is what keeps the tenant record - and therefore
 * feature and quota checks - in step. This row only says which change is owed.
 */
@IdClass(PlanUpgradeId.class)
@Entity(name = "planupgrade")
@Table(name = "tenant_billing_plan_upgrade", schema = PlatformSchema.MARKER, indexes = {
        @Index(name = "idx_tenant_billing_upgrade_tenant", columnList = "TENANT_ID"),
        @Index(name = "idx_tenant_billing_upgrade_status", columnList = "TENANT_ID, STATUS")
})
public class PlanUpgrade {

    /** The invoice that pays for this upgrade; also the primary key. */
    @Id
    @Column(name = "UPGRADE_ID", nullable = false, length = 100)
    private String upgradeId;

    @Id
    @Column(name = "TENANT_ID", nullable = false, length = 100)
    private String tenantId;

    @Enumerated(EnumType.STRING)
    @Column(name = "FROM_PLAN", nullable = false, length = 50)
    private TenantPlan fromPlan;

    @Enumerated(EnumType.STRING)
    @Column(name = "TO_PLAN", nullable = false, length = 50)
    private TenantPlan toPlan;

    @Enumerated(EnumType.STRING)
    @Column(name = "STATUS", nullable = false, length = 50)
    private PlanUpgradeStatus status;

    /** The prorated amount the invoice was raised for. Kept so a pending upgrade can be shown without the invoice. */
    @Column(name = "NET_DUE", nullable = false, precision = 12, scale = 2)
    private BigDecimal netDue;

    @Column(name = "CURRENCY", nullable = false, length = 3)
    private String currency;

    @Column(name = "CREATED_AT", nullable = false)
    private Instant createdAt;

    /** When the plan was switched; null while pending. */
    @Column(name = "APPLIED_AT")
    private Instant appliedAt;

    /** JPA-required no-arg constructor (must be public - see {@link Subscription}'s Javadoc). */
    public PlanUpgrade() {
    }

    public PlanUpgrade(String upgradeId, String tenantId, TenantPlan fromPlan, TenantPlan toPlan,
            PlanUpgradeStatus status, BigDecimal netDue, String currency, Instant createdAt, Instant appliedAt) {
        this.upgradeId = Objects.requireNonNull(upgradeId, "upgradeId must not be null");
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
        this.fromPlan = Objects.requireNonNull(fromPlan, "fromPlan must not be null");
        this.toPlan = Objects.requireNonNull(toPlan, "toPlan must not be null");
        this.status = Objects.requireNonNull(status, "status must not be null");
        this.netDue = Objects.requireNonNull(netDue, "netDue must not be null");
        this.currency = Objects.requireNonNull(currency, "currency must not be null");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
        this.appliedAt = appliedAt;
    }

    /** A pending upgrade for the invoice that pays for it. */
    public static PlanUpgrade pending(String invoiceId, String tenantId, TenantPlan fromPlan, TenantPlan toPlan,
            BigDecimal netDue, String currency, Instant createdAt) {
        return new PlanUpgrade(invoiceId, tenantId, fromPlan, toPlan, PlanUpgradeStatus.PENDING, netDue, currency,
                createdAt, null);
    }

    /**
     * A copy marked as applied.
     *
     * <p>Monotonic, like the invoice's own transition: an upgrade that is already applied is
     * returned unchanged, so a replayed confirmation can never move its {@code appliedAt}.
     *
     * @param when when the plan was switched; must not be null
     * @return the applied copy, or this instance when already applied
     */
    public PlanUpgrade applied(Instant when) {
        Objects.requireNonNull(when, "when must not be null");
        if (status == PlanUpgradeStatus.APPLIED) {
            return this;
        }
        return new PlanUpgrade(upgradeId, tenantId, fromPlan, toPlan, PlanUpgradeStatus.APPLIED, netDue, currency,
                createdAt, appliedAt != null ? appliedAt : when);
    }

    // ── Record-style accessors ────────────────────────────────────────────────

    public String upgradeId() { return upgradeId; }
    public String tenantId() { return tenantId; }
    public TenantPlan fromPlan() { return fromPlan; }
    public TenantPlan toPlan() { return toPlan; }
    public PlanUpgradeStatus status() { return status; }
    public BigDecimal netDue() { return netDue; }
    public String currency() { return currency; }
    public Instant createdAt() { return createdAt; }
    public Instant appliedAt() { return appliedAt; }

    /** The invoice that pays for this upgrade; it is the upgrade id. */
    public String invoiceId() { return upgradeId; }

    // ── JavaBean accessors ────────────────────────────────────────────────────

    public String getUpgradeId() { return upgradeId; }
    public void setUpgradeId(String upgradeId) { this.upgradeId = upgradeId; }

    public String getTenantId() { return tenantId; }
    public void setTenantId(String tenantId) { this.tenantId = tenantId; }

    public TenantPlan getFromPlan() { return fromPlan; }
    public void setFromPlan(TenantPlan fromPlan) { this.fromPlan = fromPlan; }

    public TenantPlan getToPlan() { return toPlan; }
    public void setToPlan(TenantPlan toPlan) { this.toPlan = toPlan; }

    public PlanUpgradeStatus getStatus() { return status; }
    public void setStatus(PlanUpgradeStatus status) { this.status = status; }

    public BigDecimal getNetDue() { return netDue; }
    public void setNetDue(BigDecimal netDue) { this.netDue = netDue; }

    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getAppliedAt() { return appliedAt; }
    public void setAppliedAt(Instant appliedAt) { this.appliedAt = appliedAt; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof PlanUpgrade other)) return false;
        return Objects.equals(upgradeId, other.upgradeId)
                && Objects.equals(tenantId, other.tenantId)
                && fromPlan == other.fromPlan
                && toPlan == other.toPlan
                && status == other.status
                && Objects.equals(netDue, other.netDue)
                && Objects.equals(currency, other.currency)
                && Objects.equals(createdAt, other.createdAt)
                && Objects.equals(appliedAt, other.appliedAt);
    }

    @Override
    public int hashCode() {
        return Objects.hash(upgradeId, tenantId, fromPlan, toPlan, status, netDue, currency, createdAt, appliedAt);
    }

    @Override
    public String toString() {
        return "PlanUpgrade[upgradeId=" + upgradeId + ", tenantId=" + tenantId + ", " + fromPlan + " -> " + toPlan
                + ", status=" + status + ", netDue=" + netDue + " " + currency + "]";
    }
}

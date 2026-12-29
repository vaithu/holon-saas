package com.holonplatform.multitenant.billing.internal;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.core.datastore.beans.BeanDatastoreHelper;
import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.multitenant.billing.PlanUpgrade;
import com.holonplatform.multitenant.billing.PlanUpgradeProperties;
import com.holonplatform.multitenant.billing.PlanUpgradeStatus;
import com.holonplatform.multitenant.config.TenantCoreBeanPropertyFix;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Holon Datastore helper for plan upgrades bought through the checkout.
 *
 * <p>{@link #markApplied(PlanUpgrade, Instant)} is a compare-and-set on {@code status = PENDING}:
 * two concurrent confirmations of the same payment cannot both switch the plan, and the one that
 * loses the race is told so by an affected count of zero instead of overwriting the other's
 * {@code appliedAt}.
 */
public class PlanUpgradeDatastoreHelper {

    private final BeanDatastoreHelper<PlanUpgrade> helper;

    public PlanUpgradeDatastoreHelper(Datastore datastore) {
        Objects.requireNonNull(datastore, "datastore must not be null");
        TenantCoreBeanPropertyFix.ensureRegistered();
        this.helper = BeanDatastoreHelper.of(datastore, PlanUpgrade.class);
    }

    public PlanUpgrade insert(PlanUpgrade upgrade) {
        Objects.requireNonNull(upgrade, "upgrade must not be null");
        return helper.insert(upgrade).getResult().orElse(upgrade);
    }

    public Optional<PlanUpgrade> findById(String upgradeId) {
        Objects.requireNonNull(upgradeId, "upgradeId must not be null");
        try (Stream<PlanUpgrade> results = helper.findTop(1,
                QueryFilter.eq(PlanUpgradeProperties.UPGRADE_ID, upgradeId)
                        // The upgrade id is the invoice id, which repeats across tenants.
                        .and(QueryFilter.eq(PlanUpgradeProperties.TENANT_ID,
                                BillingTenantScope.requireCurrentTenantId("read a plan upgrade"))))) {
            return results.findFirst();
        }
    }

    /** The tenant's upgrade that is still waiting for its invoice to be paid, if there is one. */
    public Optional<PlanUpgrade> findPending(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        try (Stream<PlanUpgrade> results = helper.findTop(1,
                QueryFilter.eq(PlanUpgradeProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(PlanUpgradeProperties.STATUS, PlanUpgradeStatus.PENDING)))) {
            return results.findFirst();
        }
    }

    public List<PlanUpgrade> findByTenant(String tenantId, int offset, int limit) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        try (Stream<PlanUpgrade> results = helper.findSlice(limit, offset,
                QueryFilter.eq(PlanUpgradeProperties.TENANT_ID, tenantId),
                PlanUpgradeProperties.CREATED_AT.desc())) {
            return results.toList();
        }
    }

    public long countByTenant(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return helper.count(QueryFilter.eq(PlanUpgradeProperties.TENANT_ID, tenantId));
    }

    /**
     * Moves a pending upgrade to applied with a guarded update.
     *
     * @param upgrade the upgrade that was read as pending; must not be null
     * @param when    when the plan was switched; must not be null
     * @return the number of rows updated - {@code 0} when it was no longer pending
     */
    public long markApplied(PlanUpgrade upgrade, Instant when) {
        Objects.requireNonNull(upgrade, "upgrade must not be null");
        Objects.requireNonNull(when, "when must not be null");
        return helper.bulkUpdate(
                        QueryFilter.eq(PlanUpgradeProperties.UPGRADE_ID, upgrade.upgradeId())
                                // The row was read for this tenant; the predicate keeps the
                                // compare-and-set from applying a same-id upgrade of another tenant.
                                .and(QueryFilter.eq(PlanUpgradeProperties.TENANT_ID, upgrade.tenantId()))
                                .and(QueryFilter.eq(PlanUpgradeProperties.STATUS, PlanUpgradeStatus.PENDING)))
                // Typed properties: the by-name overload binds a String, which Hibernate rejects
                // against the @Enumerated status field.
                .set(PlanUpgradeProperties.STATUS, PlanUpgradeStatus.APPLIED)
                .set(PlanUpgradeProperties.APPLIED_AT, when)
                .execute()
                .getAffectedCount();
    }

    public long deleteByTenantId(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return helper.bulkDelete(QueryFilter.eq(PlanUpgradeProperties.TENANT_ID, tenantId))
                .getAffectedCount();
    }
}

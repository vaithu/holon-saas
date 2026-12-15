package com.holonplatform.multitenant.quotas;

import java.util.Objects;

/**
 * Decides what a quota check does when it cannot answer the question, instead of answering
 * "unlimited".
 *
 * <h2>Why fail closed</h2>
 * <p>A quota check that silently returns "unlimited" is indistinguishable from a quota that is
 * not configured at all, so every misconfiguration becomes a silent overshoot: an unknown key
 * (a typo in {@code @EnforceQuota("max_contacsts")}), a plan with no limit configured, or a
 * missing tenant context all used to mean "no limit". The default policy therefore raises
 * {@link com.holonplatform.multitenant.quotas.exception.QuotaConfigurationException} for each of
 * these, and each check can be relaxed independently through the Spring Boot properties
 * {@code holon.tenant.quotas.fail-on-unknown-definition},
 * {@code holon.tenant.quotas.fail-on-missing-plan-limit} and
 * {@code holon.tenant.quotas.fail-on-missing-tenant}.
 *
 * <p>Setting a flag to {@code false} restores the previous lenient behaviour ("treat as
 * unlimited") for that case only — the escape hatch for existing applications that rely on
 * {@code @EnforceQuota} methods being callable from platform code.
 */
public final class QuotaEnforcementPolicy {

    private final boolean failOnUnknownDefinition;
    private final boolean failOnMissingPlanLimit;
    private final boolean failOnMissingTenant;

    public QuotaEnforcementPolicy(boolean failOnUnknownDefinition,
                                  boolean failOnMissingPlanLimit,
                                  boolean failOnMissingTenant) {
        this.failOnUnknownDefinition = failOnUnknownDefinition;
        this.failOnMissingPlanLimit = failOnMissingPlanLimit;
        this.failOnMissingTenant = failOnMissingTenant;
    }

    /** The default policy: every ambiguous quota check fails closed. */
    public static QuotaEnforcementPolicy strict() {
        return new QuotaEnforcementPolicy(true, true, true);
    }

    /**
     * The legacy behaviour: every ambiguous quota check is treated as "unlimited".
     * Kept as a one-call opt-out for applications that cannot yet supply the missing context.
     */
    public static QuotaEnforcementPolicy lenient() {
        return new QuotaEnforcementPolicy(false, false, false);
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Whether an unregistered quota key fails instead of being treated as unlimited. */
    public boolean failOnUnknownDefinition() {
        return failOnUnknownDefinition;
    }

    /** Whether a plan with no configured limit fails instead of being treated as unlimited. */
    public boolean failOnMissingPlanLimit() {
        return failOnMissingPlanLimit;
    }

    /**
     * Whether a check made with no tenant (or a different tenant) bound to
     * {@link com.holonplatform.multitenant.TenantContext} fails instead of being treated as
     * unlimited.
     */
    public boolean failOnMissingTenant() {
        return failOnMissingTenant;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof QuotaEnforcementPolicy other)) return false;
        return failOnUnknownDefinition == other.failOnUnknownDefinition
                && failOnMissingPlanLimit == other.failOnMissingPlanLimit
                && failOnMissingTenant == other.failOnMissingTenant;
    }

    @Override
    public int hashCode() {
        return Objects.hash(failOnUnknownDefinition, failOnMissingPlanLimit, failOnMissingTenant);
    }

    @Override
    public String toString() {
        return "QuotaEnforcementPolicy[failOnUnknownDefinition=" + failOnUnknownDefinition
                + ", failOnMissingPlanLimit=" + failOnMissingPlanLimit
                + ", failOnMissingTenant=" + failOnMissingTenant + "]";
    }

    /** Builder for {@link QuotaEnforcementPolicy}. */
    public static final class Builder {

        private boolean failOnUnknownDefinition = true;
        private boolean failOnMissingPlanLimit = true;
        private boolean failOnMissingTenant = true;

        private Builder() {
        }

        public Builder failOnUnknownDefinition(boolean fail) {
            this.failOnUnknownDefinition = fail;
            return this;
        }

        public Builder failOnMissingPlanLimit(boolean fail) {
            this.failOnMissingPlanLimit = fail;
            return this;
        }

        public Builder failOnMissingTenant(boolean fail) {
            this.failOnMissingTenant = fail;
            return this;
        }

        public QuotaEnforcementPolicy build() {
            return new QuotaEnforcementPolicy(failOnUnknownDefinition, failOnMissingPlanLimit,
                    failOnMissingTenant);
        }
    }
}

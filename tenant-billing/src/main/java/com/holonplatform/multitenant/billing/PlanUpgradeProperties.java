package com.holonplatform.multitenant.billing;

import com.holonplatform.core.Validator;
import com.holonplatform.core.property.NumericProperty;
import com.holonplatform.core.property.PathProperty;
import com.holonplatform.core.property.StringProperty;
import com.holonplatform.core.property.TemporalProperty;
import com.holonplatform.multitenant.TenantPlan;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Holon property model for {@link PlanUpgrade}.
 *
 * <p>The plan and status columns are declared as {@link PathProperty} rather than
 * {@code StringProperty}: the underlying fields are {@code @Enumerated(EnumType.STRING)} enums and
 * Hibernate validates a query argument against the field's Java type, so a String binding is
 * rejected at runtime.
 */
public interface PlanUpgradeProperties {

    StringProperty UPGRADE_ID = StringProperty.create("upgradeId")
            .withValidator(Validator.notBlank());

    StringProperty TENANT_ID = StringProperty.create("tenantId")
            .withValidator(Validator.notBlank());

    PathProperty<TenantPlan> FROM_PLAN = PathProperty.create("fromPlan", TenantPlan.class);

    PathProperty<TenantPlan> TO_PLAN = PathProperty.create("toPlan", TenantPlan.class);

    PathProperty<PlanUpgradeStatus> STATUS = PathProperty.create("status", PlanUpgradeStatus.class);

    NumericProperty<BigDecimal> NET_DUE = NumericProperty.create("netDue", BigDecimal.class);

    StringProperty CURRENCY = StringProperty.create("currency");

    TemporalProperty<Instant> CREATED_AT = TemporalProperty.create("createdAt", Instant.class);

    TemporalProperty<Instant> APPLIED_AT = TemporalProperty.create("appliedAt", Instant.class);
}

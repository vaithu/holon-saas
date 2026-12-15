package com.holonplatform.multitenant.security.mfa.internal;

import com.holonplatform.core.property.NumericProperty;
import com.holonplatform.core.property.PathProperty;
import com.holonplatform.core.property.StringProperty;
import com.holonplatform.core.property.TemporalProperty;
import com.holonplatform.multitenant.security.mfa.MfaRequirement;

import java.time.Instant;

/**
 * Holon {@code PropertySet} for {@link TenantMfaSettingEntity}.
 *
 * <p>{@link #REQUIREMENT} is a {@code PathProperty<MfaRequirement>} because the column is
 * {@code @Enumerated(EnumType.STRING)}; binding a String to it would fail in Hibernate.
 */
public interface TenantMfaSettingProperties {

    NumericProperty<Long> ID = NumericProperty.create("id", Long.class);
    StringProperty TENANT_ID = StringProperty.create("tenantId");
    PathProperty<MfaRequirement> REQUIREMENT = PathProperty.create("requirement", MfaRequirement.class);
    TemporalProperty<Instant> UPDATED_AT = TemporalProperty.create("updatedAt", Instant.class);
    StringProperty UPDATED_BY = StringProperty.create("updatedBy");
}

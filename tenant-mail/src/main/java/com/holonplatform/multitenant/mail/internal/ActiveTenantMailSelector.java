package com.holonplatform.multitenant.mail.internal;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.admin.service.TenantAdminService;
import com.holonplatform.multitenant.mail.TenantMailSelector;

import java.util.List;
import java.util.Objects;

/**
 * Default {@link TenantMailSelector}: every active tenant, optionally narrowed to those carrying a
 * feature key.
 *
 * <p>This reads the whole tenant registry on each cycle, which is fine up to a few thousand tenants
 * and simple to reason about. Past that, replace this bean with a selector that queries only
 * tenants known to have a mailbox configured.
 */
public class ActiveTenantMailSelector implements TenantMailSelector {

    private final TenantAdminService tenantAdminService;
    private final String requiredFeature;

    /**
     * @param tenantAdminService the tenant registry (not null)
     * @param requiredFeature    a feature key tenants must carry, or {@code null}/blank for all
     */
    public ActiveTenantMailSelector(TenantAdminService tenantAdminService, String requiredFeature) {
        this.tenantAdminService = Objects.requireNonNull(tenantAdminService, "tenantAdminService must not be null");
        this.requiredFeature = requiredFeature == null || requiredFeature.isBlank() ? null : requiredFeature;
    }

    @Override
    public List<TenantDetails> selectTenants() {
        return tenantAdminService.findAll().stream()
                .filter(TenantDetails::isActive)
                .filter(tenant -> requiredFeature == null || tenant.hasFeature(requiredFeature))
                .toList();
    }
}

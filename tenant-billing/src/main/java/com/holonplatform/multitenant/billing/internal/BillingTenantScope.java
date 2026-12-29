package com.holonplatform.multitenant.billing.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.billing.TenantBillingException;

/**
 * Resolves the tenant an id-only billing lookup has to be scoped to.
 *
 * <h2>Why this exists</h2>
 * <p>The billing tables are operator data: every tenant's rows live in one platform schema. The
 * natural ids are not unique across tenants — invoice numbers come from a per-tenant sequence, so
 * two tenants both have {@code INV-000001}, and every id derived from one (receipt, plan upgrade,
 * refund) inherits that. A lookup, update or delete filtered on the id alone would therefore read
 * or change another tenant's row.
 *
 * <p>Every billing service already refuses to run without the tenant it is called for
 * ({@code TenantContext.requireMatchingTenant}), so the bound tenant is the caller's tenant. When
 * none is bound this fails closed instead of falling back to an unscoped query, which would be a
 * cross-tenant read rather than an empty result.
 */
final class BillingTenantScope {

	private BillingTenantScope() {
	}

	/**
	 * @param operation what the caller is about to do, for the error message
	 * @return the tenant currently bound to this thread; never null
	 * @throws TenantBillingException when no tenant is bound
	 */
	static String requireCurrentTenantId(String operation) {
		return TenantContext.currentTenantId().orElseThrow(() -> new TenantBillingException(null,
				"Cannot " + operation + " without a bound tenant. The billing tables hold every tenant's "
						+ "rows in one platform schema and invoice-derived ids repeat across tenants, so a "
						+ "lookup by id alone could reach another tenant's row. Bind the tenant before "
						+ "calling this."));
	}
}
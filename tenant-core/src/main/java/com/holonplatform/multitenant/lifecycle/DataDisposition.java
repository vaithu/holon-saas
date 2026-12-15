package com.holonplatform.multitenant.lifecycle;

/**
 * What final disposition is applied to tenant data once the retention window after termination
 * has elapsed.
 */
public enum DataDisposition {

	/**
	 * Erase the tenant's data: invoke registered purgers, drop the tenant schema and evict its
	 * connection pool. The platform tenant record is reduced to a tombstone so the id cannot be
	 * reused to inherit anything.
	 */
	DELETE,

	/**
	 * Anonymise the tenant's data in place: invoke registered anonymisers and scrub identifying
	 * fields from the platform tenant record, keeping the tenant schema and its structure.
	 */
	ANONYMISE
}

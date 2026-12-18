package com.holonplatform.multitenant.data;

/**
 * Immutable snapshot of a {@link TenantDataSourceRegistry}'s state, for health checks, metrics and
 * diagnostics.
 *
 * <p>Two counts matter and they are not the same: {@code cachedPools} is how many entries the
 * registry holds, while {@code openPools} is how many pools are created and not yet physically
 * closed — which includes pools evicted while a connection was still checked out. The database
 * experiences {@code openPools}, so that is what the connection budget is enforced against.
 *
 * @param cachedPools           pools currently held by the registry, including the platform pool
 * @param openPools             pools created and not yet closed, including evicted-but-leased ones
 * @param maxPools              configured cache bound; {@code -1} when the implementation has none
 * @param maxConnectionsPerPool declared maximum connections per pool; {@code -1} when unknown
 * @param maxTotalConnections   global connection budget; {@code <= 0} means no budget is enforced
 * @param evictions             pools evicted to make room for another tenant
 * @param budgetRejections      pool creations refused because the budget was exhausted
 */
public record TenantPoolRegistryStatus(
		int cachedPools,
		int openPools,
		int maxPools,
		int maxConnectionsPerPool,
		long maxTotalConnections,
		long evictions,
		long budgetRejections) {

	/** Whether a global connection budget is enforced. */
	public boolean budgetEnforced() {
		return maxTotalConnections > 0 && maxConnectionsPerPool > 0;
	}

	/**
	 * How many pools the budget allows, or {@code -1} when no budget is enforced. A value of
	 * {@code 0} means a single pool may not exceed the whole budget, so no pool can be opened.
	 */
	public long budgetPools() {
		return budgetEnforced() ? maxTotalConnections / maxConnectionsPerPool : -1L;
	}
}

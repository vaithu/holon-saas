package com.holonplatform.multitenant.admin.console.internal;

import java.util.List;
import java.util.Optional;

import com.holonplatform.multitenant.admin.console.DunningSummary;

/**
 * The dunning half of the console, behind a port that mentions no billing type.
 *
 * <p>Dunning is optional even when billing is present: an application that switches the dunning
 * service off gets no dunning panel rather than an empty one.
 *
 * <p>Implementations are called with the tenant bound to the tenant context and no platform scope
 * active, because dunning state lives in the tenant's own schema.
 */
interface DunningSupport {

	/** Whether the console can read and advance a dunning case at all. */
	boolean available();

	/** The tenant's dunning case, or empty when it has none. */
	Optional<DunningSummary> dunning(String tenantId);

	/**
	 * Processes what is due for the tenant at this instant: a retry that has come due, or a grace
	 * period that has run out. The platform's own schedule decides; nothing is forced.
	 *
	 * @return the records that changed; empty when nothing was due
	 */
	List<DunningSummary> processDue(String tenantId);
}

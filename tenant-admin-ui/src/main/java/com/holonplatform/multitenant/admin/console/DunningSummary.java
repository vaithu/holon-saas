package com.holonplatform.multitenant.admin.console;

import java.time.Instant;

/**
 * The tenant's dunning case, as the console shows it. Deliberately free of billing types.
 *
 * @param tenantId          the tenant being dunned
 * @param invoiceId         the invoice the case tracks, or null when billing could not raise one
 * @param state             {@code RETRYING}, {@code GRACE}, {@code SUSPENDED} or {@code RECOVERED}
 * @param attempts          how many payment attempts the case has made
 * @param nextActionAt      when the next retry is due, or null
 * @param graceEndsAt       when the grace period ends, or null
 * @param startedAt         when the case was opened
 * @param updatedAt         when it last changed
 * @param suspendedAt       when the tenant was suspended, or null
 * @param resolvedAt        when payment resolved the case, or null
 * @param lastFailureReason what the last attempt said, or null
 */
public record DunningSummary(String tenantId, String invoiceId, String state, int attempts, Instant nextActionAt,
		Instant graceEndsAt, Instant startedAt, Instant updatedAt, Instant suspendedAt, Instant resolvedAt,
		String lastFailureReason) {

	/** Whether the case is still open and unpaid. */
	public boolean isOpen() {
		return "RETRYING".equals(state) || "GRACE".equals(state);
	}

	/**
	 * Whether the platform would act on this case at {@code now}: a retry that has come due, or a
	 * grace period that has run out. The console says so rather than offering a button that would
	 * quietly do nothing.
	 */
	public boolean isDueAt(Instant now) {
		if ("RETRYING".equals(state)) {
			return nextActionAt != null && !now.isBefore(nextActionAt);
		}
		if ("GRACE".equals(state)) {
			return graceEndsAt != null && !now.isBefore(graceEndsAt);
		}
		return false;
	}
}

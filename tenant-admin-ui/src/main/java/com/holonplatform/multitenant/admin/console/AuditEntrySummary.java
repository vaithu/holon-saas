package com.holonplatform.multitenant.admin.console;

import java.time.Instant;

/**
 * One row of a tenant's audit trail, as the console shows it.
 *
 * <p>Deliberately free of audit-module types: {@code tenant-audit} is an optional dependency, so
 * the screens read this instead of the entity. The hashes are not carried - an operator verifies
 * the chain as a whole ({@link AuditVerificationSummary}) rather than reading hashes row by row.
 *
 * @param id           the entry id, or null when the audit module does not expose one
 * @param action       what happened, e.g. {@code TENANT_SUSPENDED}
 * @param severity     the entry's severity, e.g. {@code WARNING}
 * @param actor        who performed it: a user id, an email, or {@code system}
 * @param resourceType the kind of thing affected, or null
 * @param resourceId   the id of the thing affected, or null
 * @param description  the human-readable summary
 * @param ipAddress    where the action came from, or null for background work
 * @param createdAt    when it happened
 * @param hashed       whether the entry carries a tamper-evidence hash
 */
public record AuditEntrySummary(Long id, String action, String severity, String actor, String resourceType,
		String resourceId, String description, String ipAddress, Instant createdAt, boolean hashed) {
}

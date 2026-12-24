package com.holonplatform.multitenant.admin.console.internal;

import java.util.List;
import java.util.Optional;

import com.holonplatform.multitenant.admin.console.AuditEntrySummary;
import com.holonplatform.multitenant.admin.console.AuditVerificationSummary;

/**
 * What the console needs from an audit module, and nothing more.
 *
 * <p>The port exists so the console service never loads audit types: {@code tenant-audit} is an
 * optional dependency, and a console without it answers "no audit trail" instead of failing to
 * start. Every call is made with the tenant bound by the console service, because the audit tables
 * live in the tenant's own schema.
 *
 * <h2>Filters</h2>
 * <p>The audit module can narrow a trail by action <em>or</em> by severity, and can count a
 * severity but not an action. The console therefore accepts one filter at a time and refuses a
 * combination rather than answering it from a page it cannot see the end of.
 */
interface AuditSupport {

	/** Whether an audit module is present and usable. */
	boolean available();

	/** One page of entries, newest first. */
	List<AuditEntrySummary> entries(String tenantId, int offset, int limit);

	/** How many entries the tenant has. */
	long count(String tenantId);

	/** The action names the audit module records, so the screen never hard-codes them. */
	List<String> actionNames();

	/** The severity names the audit module records. */
	List<String> severityNames();

	/**
	 * One page of entries narrowed by one filter, newest first.
	 *
	 * @param severity the severity to keep, or null for every severity
	 * @param action   the action to keep, or null for every action
	 * @throws IllegalArgumentException when both filters are given, or when a name is not one the
	 *         audit module records
	 */
	List<AuditEntrySummary> entries(String tenantId, String severity, String action, int offset, int limit);

	/**
	 * How many entries the filter selects, or empty when the audit module cannot count it - which
	 * is the case for an action filter. An unknown total is reported as unknown, never guessed.
	 */
	Optional<Long> count(String tenantId, String severity, String action);

	/** Verifies the tenant's tamper-evidence chain. */
	AuditVerificationSummary verify(String tenantId);

	/**
	 * The whole trail in the requested format.
	 *
	 * @param format one of the audit module's export formats; anything else is refused
	 */
	AuditExport export(String tenantId, String format);

	/** An export ready to be handed to a browser: a name, a content type and the bytes. */
	record AuditExport(String fileName, String contentType, byte[] content) {
	}
}

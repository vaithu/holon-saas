package com.holonplatform.multitenant.admin.console.internal;

import java.util.List;

import com.holonplatform.multitenant.admin.console.AuditEntrySummary;
import com.holonplatform.multitenant.admin.console.AuditVerificationSummary;

/**
 * What the console needs from an audit module, and nothing more.
 *
 * <p>The port exists so the console service never loads audit types: {@code tenant-audit} is an
 * optional dependency, and a console without it answers "no audit trail" instead of failing to
 * start. Every call is made with the tenant bound by the console service, because the audit tables
 * live in the tenant's own schema.
 */
interface AuditSupport {

	/** Whether an audit module is present and usable. */
	boolean available();

	/** One page of entries, newest first. */
	List<AuditEntrySummary> entries(String tenantId, int offset, int limit);

	/** How many entries the tenant has. */
	long count(String tenantId);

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

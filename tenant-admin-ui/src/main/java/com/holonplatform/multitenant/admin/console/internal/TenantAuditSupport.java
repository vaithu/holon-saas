package com.holonplatform.multitenant.admin.console.internal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;

import com.holonplatform.multitenant.admin.console.AuditEntrySummary;
import com.holonplatform.multitenant.admin.console.AuditVerificationSummary;
import com.holonplatform.multitenant.audit.AuditEntry;
import com.holonplatform.multitenant.audit.AuditExportFormat;
import com.holonplatform.multitenant.audit.AuditExportService;
import com.holonplatform.multitenant.audit.AuditIntegrityService;
import com.holonplatform.multitenant.audit.AuditIntegrityVerification;
import com.holonplatform.multitenant.audit.TenantAuditService;
import com.holonplatform.multitenant.permissions.SystemPermissionContext;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Audit-module-backed {@link AuditSupport}.
 *
 * <h2>Why the reads run as a system call</h2>
 * <p>Every audit read, verification and export carries
 * {@code @RequiresPermission({"AUDIT_VIEW", "ADMIN"})}, which is answered from the tenant's own
 * permission set. An operator has no tenant-bound permissions - they act on the control plane - so
 * the call would always be denied. The console has already authorized the operator through the
 * console authorizer, and enters {@link SystemPermissionContext} for these calls only, which is the
 * platform's sanctioned way to run a permission-guarded method on behalf of an authorized system
 * caller.
 */
class TenantAuditSupport implements AuditSupport {

	private static final Logger log = LoggerFactory.getLogger(TenantAuditSupport.class);

	private final TenantAuditService auditService;
	private final AuditIntegrityService integrityService;
	private final AuditExportService exportService;

	TenantAuditSupport(TenantAuditService auditService, AuditIntegrityService integrityService,
			AuditExportService exportService) {
		this.auditService = auditService;
		this.integrityService = integrityService;
		this.exportService = exportService;
	}

	@Override
	public boolean available() {
		return auditService != null && integrityService != null && exportService != null;
	}

	@Override
	public List<AuditEntrySummary> entries(String tenantId, int offset, int limit) {
		return SystemPermissionContext
				.callAsSystem(() -> auditService.findByTenant(tenantId, offset, limit).stream()
						.map(TenantAuditSupport::summary)
						.toList());
	}

	@Override
	public long count(String tenantId) {
		return SystemPermissionContext.callAsSystem(() -> auditService.count(tenantId));
	}

	@Override
	public AuditVerificationSummary verify(String tenantId) {
		AuditIntegrityVerification verification = SystemPermissionContext
				.callAsSystem(() -> integrityService.verify(tenantId));
		if (!verification.valid()) {
			// A broken chain is a finding an operator has to see, not a failure of the console.
			log.warn("Audit chain of tenant '{}' is not valid: {}", tenantId, verification.reason());
		}
		return new AuditVerificationSummary(verification.valid(), verification.entriesScanned(),
				verification.hashedEntries(), verification.unhashedEntries(), verification.firstInvalidEntryId(),
				verification.reason(), verification.chainStartPreviousHash());
	}

	@Override
	public AuditExport export(String tenantId, String format) {
		AuditExportFormat exportFormat = parse(format);
		ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		SystemPermissionContext.runAsSystem(() -> {
			try {
				// The streaming API is used rather than the string convenience: it is the module's
				// own export path, and it writes page by page instead of building the document twice.
				exportService.export(tenantId, exportFormat, buffer);
			} catch (IOException e) {
				throw new UncheckedIOException("Could not export the audit trail of tenant '" + tenantId + "'", e);
			}
		});
		byte[] content = buffer.toByteArray();
		boolean csv = exportFormat == AuditExportFormat.CSV;
		return new AuditExport("audit-" + tenantId + (csv ? ".csv" : ".jsonl"),
				csv ? "text/csv; charset=utf-8" : "application/x-ndjson; charset=utf-8", content);
	}

	private static AuditExportFormat parse(String format) {
		try {
			return AuditExportFormat.valueOf(format.trim().toUpperCase(java.util.Locale.ROOT));
		} catch (RuntimeException e) {
			throw new IllegalArgumentException("The tenant console exports an audit trail as "
					+ java.util.Arrays.toString(AuditExportFormat.values()) + ", not '" + format + "'");
		}
	}

	private static AuditEntrySummary summary(AuditEntry entry) {
		return new AuditEntrySummary(entry.getId(), entry.getAction() == null ? null : entry.getAction().name(),
				entry.getSeverity() == null ? null : entry.getSeverity().name(), entry.getActor(),
				entry.getResourceType(), entry.getResourceId(), entry.getDescription(), entry.getIpAddress(),
				entry.getCreatedAt(), entry.getEntryHash() != null);
	}
}

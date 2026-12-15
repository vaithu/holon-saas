package com.holonplatform.multitenant.admin.lifecycle.export;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.lifecycle.ExportFormat;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Objects;

/**
 * Context supplied to a {@link TenantDataExporter} or {@link TenantDataExportSource}.
 *
 * @param tenantId        the tenant being exported
 * @param tenant          the platform tenant record at export time
 * @param targetDirectory the directory the exporter writes into (already created by the caller)
 * @param format          the requested export format
 * @param requestedAt     when the termination/export was requested
 */
public record TenantDataExportContext(
		String tenantId,
		TenantDetails tenant,
		Path targetDirectory,
		ExportFormat format,
		Instant requestedAt) {

	public TenantDataExportContext {
		Objects.requireNonNull(tenantId, "tenantId must not be null");
		Objects.requireNonNull(tenant, "tenant must not be null");
		Objects.requireNonNull(targetDirectory, "targetDirectory must not be null");
		Objects.requireNonNull(format, "format must not be null");
		if (requestedAt == null) {
			requestedAt = Instant.now();
		}
	}
}

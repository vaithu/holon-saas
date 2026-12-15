package com.holonplatform.multitenant.admin.lifecycle.export;

import com.holonplatform.multitenant.lifecycle.ExportFormat;

/**
 * SPI for producing a tenant data export before a tenant is terminated.
 *
 * <p>The framework ships two implementations, {@link JsonlTenantDataExporter} and
 * {@link CsvTenantDataExporter}, backed by the registered {@link TenantDataExportSource} beans.
 * Applications with tenant tables of their own add a {@link TenantDataExportSource} rather than
 * a new exporter, unless they need a format other than JSONL/CSV.
 *
 * <p>An exporter is called while the tenant is {@code SUSPENDED} or {@code TERMINATING} and its
 * data still exists. The tenant is bound to {@link com.holonplatform.multitenant.TenantContext}
 * for the duration of the call, so tenant-aware data access reaches the tenant's own schema.
 * Exporters must overwrite their output deterministically (re-running after a crash must not
 * duplicate data), and failures must be thrown: the termination is then left
 * {@code TERMINATING} and retried.
 */
public interface TenantDataExporter {

	/**
	 * The format this exporter produces.
	 */
	ExportFormat format();

	/**
	 * Exports the tenant's data.
	 *
	 * @param context export context; never null
	 * @return the export result; never null
	 * @throws Exception when the export cannot be produced
	 */
	ExportResult export(TenantDataExportContext context) throws Exception;
}

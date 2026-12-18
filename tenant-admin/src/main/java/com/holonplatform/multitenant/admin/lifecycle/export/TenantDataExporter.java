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
	 * Whether this exporter writes anything beyond the platform tenant registry row.
	 *
	 * <p>Termination treats an export as the tenant's only copy of its data, so an exporter that
	 * would produce nothing but the registry row must say so: the framework then fails closed
	 * (when {@code holon.tenant.lifecycle.export-required} is true) instead of recording the
	 * tenant as {@code EXPORTED} after writing no tenant data at all. The built-in JSONL/CSV
	 * exporters return {@code false} when neither a {@link TenantDataExportSource} bean nor a
	 * {@link com.holonplatform.multitenant.lifecycle.TenantTableDataAccess} bean is registered;
	 * the framework's own tenant tables are tenant data.
	 *
	 * <p>Defaults to {@code true}, so a custom exporter is assumed to export the tenant's data
	 * unless it declares otherwise.
	 *
	 * @return {@code true} when {@link #export(TenantDataExportContext)} writes tenant data
	 */
	default boolean exportsTenantData() {
		return true;
	}

	/**
	 * Exports the tenant's data.
	 *
	 * @param context export context; never null
	 * @return the export result; never null
	 * @throws Exception when the export cannot be produced
	 */
	ExportResult export(TenantDataExportContext context) throws Exception;
}

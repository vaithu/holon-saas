package com.holonplatform.multitenant.admin.lifecycle.export;

import java.util.List;
import java.util.Map;

/**
 * SPI for contributing a named dataset to a tenant data export.
 *
 * <p>The built-in JSONL and CSV exporters run every {@link TenantDataExportSource} bean and
 * merge its rows with the framework's own {@code tenant_registry} dataset. A source is called
 * with the tenant bound to {@link com.holonplatform.multitenant.TenantContext}, so it may query
 * tenant-scoped tables directly through the tenant-aware DataSource / repositories.
 *
 * <p>Returning an empty list is valid (the dataset is simply absent from the export). Throwing
 * fails the export and therefore the termination step; that is intentional, because a silently
 * missing dataset would make the "export before erase" guarantee false.
 */
public interface TenantDataExportSource {

	/**
	 * Stable dataset name; also used to derive the CSV file name. Must not be blank and must not
	 * contain path separators.
	 */
	String datasetName();

	/**
	 * Returns the rows for this dataset. Each row is a column/value map in iteration order.
	 *
	 * @param context export context; never null
	 */
	List<Map<String, Object>> rows(TenantDataExportContext context);
}

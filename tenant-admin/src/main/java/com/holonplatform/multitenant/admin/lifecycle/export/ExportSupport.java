package com.holonplatform.multitenant.admin.lifecycle.export;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.lifecycle.TenantTableDataAccess;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Shared row collection/filename helpers for the built-in exporters.
 */
final class ExportSupport {

	static final String TENANT_REGISTRY_DATASET = "tenant_registry";

	private ExportSupport() {
	}

	/**
	 * Collects the framework's tenant registry dataset plus every registered source, in
	 * registration order, grouped by dataset name.
	 */
	static Map<String, List<Map<String, Object>>> collectDatasets(TenantDataExportContext context,
			List<TenantDataExportSource> sources) {
		return collectDatasets(context, sources, null);
	}

	/**
	 * Collects the framework's tenant registry dataset, every registered source and — when a
	 * {@link TenantTableDataAccess} was supplied — the framework's own tenant tables, one dataset
	 * per table name.
	 */
	static Map<String, List<Map<String, Object>>> collectDatasets(TenantDataExportContext context,
			List<TenantDataExportSource> sources, TenantTableDataAccess tenantTableDataAccess) {
		Map<String, List<Map<String, Object>>> datasets = new LinkedHashMap<>();
		List<Map<String, Object>> registryRows = new ArrayList<>();
		registryRows.add(tenantRegistryRow(context.tenant()));
		datasets.put(TENANT_REGISTRY_DATASET, registryRows);
		if (sources != null) {
			for (TenantDataExportSource source : sources) {
				if (source == null) {
					continue;
				}
				String name = source.datasetName();
				if (name == null || name.isBlank()) {
					throw new IllegalStateException(
							"TenantDataExportSource " + source.getClass().getName() + " has a blank datasetName");
				}
				List<Map<String, Object>> rows = source.rows(context);
				if (rows == null || rows.isEmpty()) {
					continue;
				}
				datasets.computeIfAbsent(name, k -> new ArrayList<>()).addAll(rows);
			}
		}
		if (tenantTableDataAccess != null) {
			mergeFrameworkDatasets(datasets, context.tenantId(), tenantTableDataAccess);
		}
		return datasets;
	}

	private static void mergeFrameworkDatasets(Map<String, List<Map<String, Object>>> datasets,
			String tenantId, TenantTableDataAccess tenantTableDataAccess) {
		Map<String, List<Map<String, Object>>> frameworkDatasets;
		try {
			frameworkDatasets = tenantTableDataAccess.readDatasets(tenantId);
		} catch (Exception e) {
			// A read failure must abort the export: silently dropping the framework tables would
			// produce a file that looks complete while the tenant's rows are about to be erased.
			throw new IllegalStateException(
					"Failed to read framework tenant data for tenant '" + tenantId + "'", e);
		}
		if (frameworkDatasets == null || frameworkDatasets.isEmpty()) {
			return;
		}
		for (Map.Entry<String, List<Map<String, Object>>> entry : frameworkDatasets.entrySet()) {
			String name = entry.getKey();
			if (name == null || name.isBlank()) {
				throw new IllegalStateException("TenantTableDataAccess "
						+ tenantTableDataAccess.getClass().getName() + " returned a blank dataset name");
			}
			List<Map<String, Object>> rows = entry.getValue();
			if (rows == null || rows.isEmpty()) {
				continue;
			}
			datasets.computeIfAbsent(name, k -> new ArrayList<>()).addAll(rows);
		}
	}

	static Map<String, Object> tenantRegistryRow(TenantDetails tenant) {
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("tenant_id", tenant.tenantId());
		row.put("name", tenant.name());
		row.put("plan", tenant.plan());
		row.put("status", tenant.status());
		row.put("locale", tenant.locale());
		row.put("timezone", tenant.timezone());
		row.put("theme", tenant.theme());
		row.put("features", tenant.features());
		row.put("attributes", tenant.attributes());
		return row;
	}

	/**
	 * Makes a safe file-name component from an arbitrary dataset/tenant string: rejects path
	 * traversal by replacing anything outside {@code [A-Za-z0-9._-]} with {@code _}.
	 */
	static String safeFileName(String raw) {
		String value = raw == null ? "" : raw.trim();
		StringBuilder out = new StringBuilder(value.length());
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
					|| (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-') {
				out.append(c);
			} else {
				out.append('_');
			}
		}
		String name = out.toString();
		if (name.isEmpty() || name.equals(".") || name.equals("..")) {
			return "dataset";
		}
		return name;
	}

	/** Escapes one CSV field per RFC 4180. */
	static String csvValue(Object value) {
		if (value == null) {
			return "";
		}
		String text = String.valueOf(value);
		if (text.indexOf(',') >= 0 || text.indexOf('"') >= 0
				|| text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0) {
			return '"' + text.replace("\"", "\"\"") + '"';
		}
		return text;
	}

	/** Union of column keys across rows, preserving first-seen order. */
	static Set<String> columnNames(List<Map<String, Object>> rows) {
		Set<String> columns = new LinkedHashSet<>();
		for (Map<String, Object> row : rows) {
			if (row != null) {
				for (String key : row.keySet()) {
					if (key != null) {
						columns.add(key);
					}
				}
			}
		}
		return columns;
	}

	static void requireContext(TenantDataExportContext context) {
		Objects.requireNonNull(context, "context must not be null");
	}
}

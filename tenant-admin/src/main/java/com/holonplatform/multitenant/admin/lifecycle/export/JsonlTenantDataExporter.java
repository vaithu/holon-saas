package com.holonplatform.multitenant.admin.lifecycle.export;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.holonplatform.multitenant.lifecycle.ExportFormat;
import com.holonplatform.multitenant.lifecycle.TenantTableDataAccess;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Built-in {@link ExportFormat#JSONL} exporter.
 *
 * <p>Writes one file, {@code <tenantId>.jsonl}, inside the context's target directory. Each
 * line is one JSON object with a {@code dataset} field plus the row's columns. Re-running
 * truncates and rewrites the file, so a retry after a crash produces the same artifact.
 */
public class JsonlTenantDataExporter implements TenantDataExporter {

	private final List<TenantDataExportSource> sources;
	/** Nullable: when present, the framework's own tenant tables are exported as datasets too. */
	private final TenantTableDataAccess tenantTableDataAccess;
	private final ObjectMapper objectMapper = new ObjectMapper();

	public JsonlTenantDataExporter() {
		this(List.of(), null);
	}

	public JsonlTenantDataExporter(List<TenantDataExportSource> sources) {
		this(sources, null);
	}

	public JsonlTenantDataExporter(List<TenantDataExportSource> sources,
			TenantTableDataAccess tenantTableDataAccess) {
		this.sources = sources == null ? List.of() : List.copyOf(sources);
		this.tenantTableDataAccess = tenantTableDataAccess;
	}

	@Override
	public ExportFormat format() {
		return ExportFormat.JSONL;
	}

	/**
	 * The framework's own tenant tables are tenant data: with a {@link TenantTableDataAccess} the
	 * exporter writes them even when no application source is registered. Without either, the
	 * file would contain only the platform tenant registry row, which is not the tenant's data.
	 */
	@Override
	public boolean exportsTenantData() {
		return !sources.isEmpty() || tenantTableDataAccess != null;
	}

	@Override
	public ExportResult export(TenantDataExportContext context) throws IOException {
		ExportSupport.requireContext(context);
		Path directory = context.targetDirectory();
		Files.createDirectories(directory);
		Path file = directory.resolve(ExportSupport.safeFileName(context.tenantId()) + ".jsonl");
		Map<String, List<Map<String, Object>>> datasets =
				ExportSupport.collectDatasets(context, sources, tenantTableDataAccess);
		long rowsWritten = 0;
		try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
				StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
			for (Map.Entry<String, List<Map<String, Object>>> entry : datasets.entrySet()) {
				for (Map<String, Object> row : entry.getValue()) {
					Map<String, Object> line = new LinkedHashMap<>();
					line.put("dataset", entry.getKey());
					if (row != null) {
						line.putAll(row);
					}
					writer.write(objectMapper.writeValueAsString(line));
					writer.newLine();
					rowsWritten++;
				}
			}
		}
		return new ExportResult(ExportFormat.JSONL, file.toAbsolutePath(), rowsWritten);
	}
}

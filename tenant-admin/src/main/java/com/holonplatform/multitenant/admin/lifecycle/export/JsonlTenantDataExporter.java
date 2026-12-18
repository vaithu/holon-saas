package com.holonplatform.multitenant.admin.lifecycle.export;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.holonplatform.multitenant.lifecycle.ExportFormat;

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
	private final ObjectMapper objectMapper = new ObjectMapper();

	public JsonlTenantDataExporter() {
		this(List.of());
	}

	public JsonlTenantDataExporter(List<TenantDataExportSource> sources) {
		this.sources = sources == null ? List.of() : List.copyOf(sources);
	}

	@Override
	public ExportFormat format() {
		return ExportFormat.JSONL;
	}

	/**
	 * {@code false} without sources: the file would contain only the platform tenant registry
	 * row, which is not the tenant's data.
	 */
	@Override
	public boolean exportsTenantData() {
		return !sources.isEmpty();
	}

	@Override
	public ExportResult export(TenantDataExportContext context) throws IOException {
		ExportSupport.requireContext(context);
		Path directory = context.targetDirectory();
		Files.createDirectories(directory);
		Path file = directory.resolve(ExportSupport.safeFileName(context.tenantId()) + ".jsonl");
		Map<String, List<Map<String, Object>>> datasets = ExportSupport.collectDatasets(context, sources);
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

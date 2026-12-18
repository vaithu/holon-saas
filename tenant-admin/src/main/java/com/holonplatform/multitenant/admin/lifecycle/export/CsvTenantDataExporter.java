package com.holonplatform.multitenant.admin.lifecycle.export;

import com.holonplatform.multitenant.lifecycle.ExportFormat;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Built-in {@link ExportFormat#CSV} exporter.
 *
 * <p>Writes one CSV file per dataset into {@code <targetDirectory>/<tenantId>-csv/}; the
 * {@link ExportResult#outputPath()} is that directory. Column order is the first-seen order of
 * keys across the dataset's rows; CSV fields are RFC 4180 escaped. Re-running overwrites the
 * files, so retries are idempotent.
 */
public class CsvTenantDataExporter implements TenantDataExporter {

	private final List<TenantDataExportSource> sources;

	public CsvTenantDataExporter() {
		this(List.of());
	}

	public CsvTenantDataExporter(List<TenantDataExportSource> sources) {
		this.sources = sources == null ? List.of() : List.copyOf(sources);
	}

	@Override
	public ExportFormat format() {
		return ExportFormat.CSV;
	}

	/**
	 * {@code false} without sources: the output would contain only the platform tenant registry
	 * row, which is not the tenant's data.
	 */
	@Override
	public boolean exportsTenantData() {
		return !sources.isEmpty();
	}

	@Override
	public ExportResult export(TenantDataExportContext context) throws IOException {
		ExportSupport.requireContext(context);
		Path directory = context.targetDirectory()
				.resolve(ExportSupport.safeFileName(context.tenantId()) + "-csv");
		Files.createDirectories(directory);
		Map<String, List<Map<String, Object>>> datasets = ExportSupport.collectDatasets(context, sources);
		Set<String> usedNames = new HashSet<>();
		long rowsWritten = 0;
		for (Map.Entry<String, List<Map<String, Object>>> entry : datasets.entrySet()) {
			List<Map<String, Object>> rows = entry.getValue();
			if (rows == null || rows.isEmpty()) {
				continue;
			}
			Set<String> columns = ExportSupport.columnNames(rows);
			if (columns.isEmpty()) {
				continue;
			}
			String baseName = ExportSupport.safeFileName(entry.getKey());
			String fileName = baseName;
			int suffix = 2;
			while (!usedNames.add(fileName.toLowerCase(java.util.Locale.ROOT))) {
				fileName = baseName + "-" + suffix++;
			}
			Path file = directory.resolve(fileName + ".csv");
			try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
					StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
				writeRow(writer, columns.toArray(String[]::new));
				for (Map<String, Object> row : rows) {
					String[] values = new String[columns.size()];
					int i = 0;
					for (String column : columns) {
						values[i++] = ExportSupport.csvValue(row == null ? null : row.get(column));
					}
					writeRow(writer, values);
					rowsWritten++;
				}
			}
		}
		return new ExportResult(ExportFormat.CSV, directory.toAbsolutePath(), rowsWritten);
	}

	private static void writeRow(BufferedWriter writer, String[] values) throws IOException {
		for (int i = 0; i < values.length; i++) {
			if (i > 0) {
				writer.write(',');
			}
			writer.write(values[i] == null ? "" : values[i]);
		}
		writer.newLine();
	}
}

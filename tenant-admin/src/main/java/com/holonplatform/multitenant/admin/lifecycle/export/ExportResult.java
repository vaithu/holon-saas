package com.holonplatform.multitenant.admin.lifecycle.export;

import com.holonplatform.multitenant.lifecycle.ExportFormat;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Outcome of one exporter run.
 *
 * @param format     the format produced
 * @param outputPath the file (JSONL) or directory (CSV) written, absolute
 * @param rowCount   total number of data rows written
 */
public record ExportResult(ExportFormat format, Path outputPath, long rowCount) {

	public ExportResult {
		Objects.requireNonNull(format, "format must not be null");
		Objects.requireNonNull(outputPath, "outputPath must not be null");
		if (rowCount < 0) {
			throw new IllegalArgumentException("rowCount must not be negative");
		}
	}
}

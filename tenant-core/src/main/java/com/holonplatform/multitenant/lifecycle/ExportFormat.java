package com.holonplatform.multitenant.lifecycle;

/**
 * Serialization format for a tenant data export produced before termination.
 */
public enum ExportFormat {

	/** Newline-delimited JSON: one JSON object per row, each carrying a {@code dataset} field. */
	JSONL,

	/** Comma-separated values: one file per dataset inside the export directory. */
	CSV
}

package com.holonplatform.multitenant.audit;

/**
 * Wire formats supported by {@link AuditExportService}.
 *
 * @since 1.1.0
 */
public enum AuditExportFormat {

    /** One JSON object per line (newline-delimited JSON), UTF-8. */
    JSONL,

    /** RFC 4180 comma-separated values with a header row, UTF-8. */
    CSV
}

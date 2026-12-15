package com.holonplatform.multitenant.audit;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * Streaming export of a tenant's audit log for compliance hand-off and archival.
 *
 * <p>This is the framework's single export path (owned by the operations module); other modules
 * must reuse it instead of reading {@code audit_entries} themselves. Entries are read in
 * pages so exporting a large log does not load it into memory, and the caller's stream is
 * flushed but never closed.
 *
 * <p>Exported entries include {@code previousHash}/{@code entryHash} so an archive can later be
 * used as an integrity anchor (see {@link AuditIntegrityService#verify(String, String)}).
 *
 * @since 1.1.0
 */
public interface AuditExportService {

    /**
     * Writes every audit entry of the tenant, oldest first, to {@code out} in the requested
     * format.
     *
     * @param tenantId the tenant; must not be null
     * @param format   the export format; must not be null
     * @param out      destination stream — flushed, not closed; must not be null
     * @throws IOException if writing fails
     */
    void export(String tenantId, AuditExportFormat format, OutputStream out) throws IOException;

    /**
     * Convenience overload returning the export as a UTF-8 string — intended for small logs and
     * tests; prefer the streaming method for production exports.
     *
     * @param tenantId the tenant; must not be null
     * @param format   the export format; must not be null
     * @return the exported content
     */
    default String exportToString(String tenantId, AuditExportFormat format) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try {
            export(tenantId, format, buffer);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return buffer.toString(StandardCharsets.UTF_8);
    }
}

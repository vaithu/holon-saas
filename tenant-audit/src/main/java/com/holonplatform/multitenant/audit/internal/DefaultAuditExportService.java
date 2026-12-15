package com.holonplatform.multitenant.audit.internal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.audit.AuditEntry;
import com.holonplatform.multitenant.audit.AuditExportFormat;
import com.holonplatform.multitenant.audit.AuditExportService;
import com.holonplatform.multitenant.audit.TenantAuditService;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Default {@link AuditExportService}, paging through {@link TenantAuditService#findByTenant}.
 *
 * <p>Deliberately reuses the permission-gated service instead of the datastore helper: an
 * export is a read of the audit trail and must pass the same {@code AUDIT_VIEW}/{@code ADMIN}
 * check as any other read. The export method itself also carries the gate so that a caller
 * talking to this bean directly cannot bypass it.
 *
 * <p>Pages are 500 entries. The caller's stream is flushed, never closed.
 *
 * @since 1.1.0
 */
public class DefaultAuditExportService implements AuditExportService {

    public static final int DEFAULT_PAGE_SIZE = 500;

    private static final String[] CSV_HEADER = {
            "id", "tenantId", "action", "actor", "resourceType", "resourceId",
            "description", "ipAddress", "severity", "createdAt", "previousHash", "entryHash"
    };

    private final TenantAuditService auditService;
    private final int pageSize;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public DefaultAuditExportService(TenantAuditService auditService) {
        this(auditService, DEFAULT_PAGE_SIZE);
    }

    public DefaultAuditExportService(TenantAuditService auditService, int pageSize) {
        this.auditService = Objects.requireNonNull(auditService, "auditService must not be null");
        if (pageSize <= 0) {
            throw new IllegalArgumentException("pageSize must be greater than zero");
        }
        this.pageSize = pageSize;
    }

    @Override
    @RequiresPermission({"AUDIT_VIEW", "ADMIN"})
    public void export(String tenantId, AuditExportFormat format, OutputStream out) throws IOException {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(format, "format must not be null");
        Objects.requireNonNull(out, "out must not be null");
        TenantContext.requireMatchingTenant(tenantId);

        Writer writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
        switch (format) {
            case JSONL -> writeJsonl(tenantId, writer);
            case CSV -> writeCsv(tenantId, writer);
            default -> throw new IllegalArgumentException("Unsupported audit export format: " + format);
        }
        writer.flush();
    }

    private void writeJsonl(String tenantId, Writer writer) throws IOException {
        int offset = 0;
        while (true) {
            List<AuditEntry> page = auditService.findByTenant(tenantId, offset, pageSize);
            if (page.isEmpty()) {
                return;
            }
            for (AuditEntry entry : page) {
                writer.write(objectMapper.writeValueAsString(toRecord(entry)));
                writer.write('\n');
            }
            if (page.size() < pageSize) {
                return;
            }
            offset += page.size();
        }
    }

    private void writeCsv(String tenantId, Writer writer) throws IOException {
        writer.write(String.join(",", CSV_HEADER));
        writer.write('\n');
        int offset = 0;
        while (true) {
            List<AuditEntry> page = auditService.findByTenant(tenantId, offset, pageSize);
            if (page.isEmpty()) {
                return;
            }
            for (AuditEntry entry : page) {
                writer.write(csv(entry.getId()));
                writer.write(',');
                writer.write(csv(entry.getTenantId()));
                writer.write(',');
                writer.write(csv(entry.getAction() != null ? entry.getAction().name() : null));
                writer.write(',');
                writer.write(csv(entry.getActor()));
                writer.write(',');
                writer.write(csv(entry.getResourceType()));
                writer.write(',');
                writer.write(csv(entry.getResourceId()));
                writer.write(',');
                writer.write(csv(entry.getDescription()));
                writer.write(',');
                writer.write(csv(entry.getIpAddress()));
                writer.write(',');
                writer.write(csv(entry.getSeverity() != null ? entry.getSeverity().name() : null));
                writer.write(',');
                writer.write(csv(entry.getCreatedAt() != null ? entry.getCreatedAt().toString() : null));
                writer.write(',');
                writer.write(csv(entry.getPreviousHash()));
                writer.write(',');
                writer.write(csv(entry.getEntryHash()));
                writer.write('\n');
            }
            if (page.size() < pageSize) {
                return;
            }
            offset += page.size();
        }
    }

    private Map<String, Object> toRecord(AuditEntry entry) {
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("id", entry.getId());
        record.put("tenantId", entry.getTenantId());
        record.put("action", entry.getAction() != null ? entry.getAction().name() : null);
        record.put("actor", entry.getActor());
        record.put("resourceType", entry.getResourceType());
        record.put("resourceId", entry.getResourceId());
        record.put("description", entry.getDescription());
        record.put("ipAddress", entry.getIpAddress());
        record.put("severity", entry.getSeverity() != null ? entry.getSeverity().name() : null);
        record.put("createdAt", entry.getCreatedAt() != null ? entry.getCreatedAt().toString() : null);
        record.put("previousHash", entry.getPreviousHash());
        record.put("entryHash", entry.getEntryHash());
        return record;
    }

    /**
     * RFC 4180 field escaping: quote when the value contains a comma, quote, CR or LF and
     * double any embedded quote. Spreading the escaping inline (instead of a CSV library) is
     * intentional for three columns — it is exact, and it avoids a dependency for one format.
     */
    private static String csv(Object raw) {
        if (raw == null) {
            return "";
        }
        String value = raw.toString();
        boolean needsQuoting = value.indexOf(',') >= 0
                || value.indexOf('"') >= 0
                || value.indexOf('\n') >= 0
                || value.indexOf('\r') >= 0;
        if (!needsQuoting) {
            return value;
        }
        return '"' + value.replace("\"", "\"\"") + '"';
    }
}

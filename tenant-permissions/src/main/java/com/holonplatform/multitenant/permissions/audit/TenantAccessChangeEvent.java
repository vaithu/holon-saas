package com.holonplatform.multitenant.permissions.audit;

import org.springframework.context.ApplicationEvent;

import java.time.Instant;
import java.util.Objects;

/**
 * Spring application event describing a role, permission or user-access change.
 *
 * <h2>Why events rather than direct audit calls</h2>
 * <p>The {@code tenant-audit} module depends on {@code tenant-permissions}, so this module cannot
 * depend back on {@code TenantAuditService} without creating a Maven reactor cycle. Publishing a
 * Spring event keeps audit recording decoupled: an application (or the starter) can register a
 * listener that maps this event onto {@code TenantAuditService.log(...)}. The event carries all
 * fields an audit entry needs (tenant, actor, subject, detail, timestamp).
 */
public class TenantAccessChangeEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1L;

    private final String tenantId;
    private final TenantAccessChangeType type;
    private final String subject;
    private final String detail;
    private final String actor;
    private final Instant occurredAt;

    public TenantAccessChangeEvent(Object source, String tenantId, TenantAccessChangeType type,
                                   String subject, String detail, String actor) {
        super(source);
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
        this.type = Objects.requireNonNull(type, "type must not be null");
        this.subject = subject;
        this.detail = detail;
        this.actor = actor != null && !actor.isBlank() ? actor : "system";
        this.occurredAt = Instant.now();
    }

    public String getTenantId() { return tenantId; }

    public TenantAccessChangeType getType() { return type; }

    /** Role name, permission name, or user identifier the change applies to (nullable). */
    public String getSubject() { return subject; }

    public String getDetail() { return detail; }

    public String getActor() { return actor; }

    public Instant getOccurredAt() { return occurredAt; }
}

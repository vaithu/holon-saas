package com.holonplatform.multitenant.security.audit;

import org.springframework.context.ApplicationEvent;

import java.util.Objects;

/**
 * Spring application event describing an identity-platform security change.
 *
 * <p>Events are always published, so applications can audit identity changes without depending on
 * the tenant-audit module. When {@code holon-multi-tenant-audit} is present, the optional
 * {@link TenantAuditIdentityAuditListener} records the same event through
 * {@code TenantAuditService}.
 */
public class IdentityAuditEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1L;

    private final String tenantId;
    private final IdentityAuditAction action;
    private final String actor;
    private final String resourceType;
    private final String resourceId;
    private final String description;

    public IdentityAuditEvent(Object source, String tenantId, IdentityAuditAction action, String actor,
                              String resourceType, String resourceId, String description) {
        super(source);
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
        this.action = Objects.requireNonNull(action, "action must not be null");
        this.actor = actor != null && !actor.isBlank() ? actor : "system";
        this.resourceType = resourceType;
        this.resourceId = resourceId;
        this.description = description;
    }

    public String getTenantId() { return tenantId; }

    public IdentityAuditAction getAction() { return action; }

    public String getActor() { return actor; }

    public String getResourceType() { return resourceType; }

    public String getResourceId() { return resourceId; }

    public String getDescription() { return description; }
}

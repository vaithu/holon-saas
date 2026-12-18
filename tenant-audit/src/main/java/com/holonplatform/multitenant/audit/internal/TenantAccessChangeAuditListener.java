package com.holonplatform.multitenant.audit.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.audit.AuditAction;
import com.holonplatform.multitenant.audit.AuditEntry;
import com.holonplatform.multitenant.audit.AuditSeverity;
import com.holonplatform.multitenant.audit.TenantAuditService;
import com.holonplatform.multitenant.permissions.audit.TenantAccessChangeEvent;
import com.holonplatform.multitenant.permissions.audit.TenantAccessChangeType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;

import java.util.Objects;

/**
 * Records {@link TenantAccessChangeEvent}s — every role, permission and user-membership change
 * published by {@code tenant-permissions} — into the tenant audit log.
 *
 * <h2>Why the listener lives here and not in tenant-permissions</h2>
 * <p>{@code tenant-audit} depends on {@code tenant-permissions}, so the dependency cannot run the
 * other way without a Maven reactor cycle. The permissions module therefore publishes an event
 * and this listener closes the loop. Before it existed, a permission grant or a role deletion
 * left no audit trail at all — the review's "audit of role/user/permission/invitation changes"
 * gap — even though those are exactly the changes an incident investigation starts from.
 *
 * <h2>Failure policy</h2>
 * <p>The access change has already happened by the time the event is published, so a failure to
 * record it must never propagate and break the operation that succeeded. Every failure is logged
 * and swallowed. The entry is written with {@code TenantContext} bound to the event's tenant:
 * when the publishing thread already has that tenant bound it is used directly, otherwise the
 * tenant is loaded through {@link TenantDetailsLoader}. If neither is possible the entry is
 * skipped rather than written into the wrong tenant's schema.
 */
public class TenantAccessChangeAuditListener {

    private static final Logger log = LoggerFactory.getLogger(TenantAccessChangeAuditListener.class);

    private final TenantAuditService auditService;
    private final ObjectProvider<TenantDetailsLoader> tenantDetailsLoaderProvider;

    public TenantAccessChangeAuditListener(TenantAuditService auditService,
                                           ObjectProvider<TenantDetailsLoader> tenantDetailsLoaderProvider) {
        this.auditService = Objects.requireNonNull(auditService, "auditService must not be null");
        this.tenantDetailsLoaderProvider = tenantDetailsLoaderProvider;
    }

    @EventListener
    public void onAccessChange(TenantAccessChangeEvent event) {
        if (event == null) {
            return;
        }
        String tenantId = event.getTenantId();
        AuditEntry entry = toAuditEntry(event);
        try {
            TenantContext.get()
                    .filter(bound -> bound.tenantId().equals(tenantId))
                    .ifPresentOrElse(bound -> auditService.log(entry),
                            () -> recordUsingLoader(tenantId, entry));
        } catch (RuntimeException e) {
            // The access change already succeeded; losing its audit record must not turn a
            // successful permission change into a failed request.
            log.warn("Failed to record access-change audit entry {} for tenant '{}'",
                    event.getType(), tenantId, e);
        }
    }

    private void recordUsingLoader(String tenantId, AuditEntry entry) {
        TenantDetailsLoader loader = tenantDetailsLoaderProvider != null
                ? tenantDetailsLoaderProvider.getIfAvailable() : null;
        if (loader == null) {
            log.warn("No TenantContext bound and no TenantDetailsLoader available — "
                    + "access-change audit entry for tenant '{}' was not persisted", tenantId);
            return;
        }
        TenantDetails tenant;
        try {
            tenant = loader.load(tenantId);
        } catch (RuntimeException e) {
            log.warn("Could not load tenant '{}' to persist access-change audit entry", tenantId, e);
            return;
        }
        TenantContextTemplate.run(tenant, () -> auditService.log(entry));
    }

    private static AuditEntry toAuditEntry(TenantAccessChangeEvent event) {
        return AuditEntry.builder(event.getTenantId(), mapAction(event.getType()))
                .actor(event.getActor())
                .resourceType(resourceType(event.getType()))
                .resourceId(event.getSubject())
                .description(description(event))
                .severity(severity(event.getType()))
                .build();
    }

    private static AuditAction mapAction(TenantAccessChangeType type) {
        return switch (type) {
            case ROLE_CREATED, USER_ADDED, DEFAULT_PERMISSIONS_SEEDED,
                 INVITATION_CREATED, INVITATION_ACCEPTED -> AuditAction.CREATE;
            case ROLE_DELETED, USER_REMOVED, INVITATION_REVOKED -> AuditAction.DELETE;
            case USER_ROLE_CHANGED -> AuditAction.USER_ROLE_CHANGED;
            // AuditAction has no dedicated vocabulary for permission grants/revocations or for
            // user suspension; UPDATE with an explicit description and resource type keeps the
            // entry queryable without inventing enum constants that consumers would have to
            // understand. Applications that need a richer vocabulary can register their own
            // listener alongside this one.
            default -> AuditAction.UPDATE;
        };
    }

    private static String resourceType(TenantAccessChangeType type) {
        return switch (type) {
            case ROLE_CREATED, ROLE_DELETED, ROLE_OVERRIDE_CHANGED, ROLE_VIEW_RESET, ROLE_RESET ->
                    "Role";
            case USER_ADDED, USER_REMOVED, USER_ROLE_CHANGED, USER_SUSPENDED, USER_ACTIVATED ->
                    "User";
            case INVITATION_CREATED, INVITATION_ACCEPTED, INVITATION_REVOKED -> "Invitation";
            default -> "Permission";
        };
    }

    private static AuditSeverity severity(TenantAccessChangeType type) {
        // Anything that removes access is the interesting case during an investigation, so it is
        // recorded as WARNING. Nothing here is CRITICAL: elevating an administrative permission
        // change to CRITICAL would page on-call for routine role administration, and the
        // CriticalAuditNotifier exists for genuinely destructive events.
        return switch (type) {
            case PERMISSIONS_REVOKED, PERMISSIONS_CLEARED, ROLE_DELETED, ROLE_RESET, ROLE_VIEW_RESET,
                 USER_REMOVED, USER_SUSPENDED, INVITATION_REVOKED -> AuditSeverity.WARNING;
            default -> AuditSeverity.INFO;
        };
    }

    private static String description(TenantAccessChangeEvent event) {
        String base = event.getType().name();
        String detail = event.getDetail();
        return (detail == null || detail.isBlank()) ? base : base + ": " + detail;
    }

}

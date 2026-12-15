package com.holonplatform.multitenant.security.audit;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.audit.AuditAction;
import com.holonplatform.multitenant.audit.AuditEntry;
import com.holonplatform.multitenant.audit.AuditSeverity;
import com.holonplatform.multitenant.audit.TenantAuditService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;

import java.util.Objects;

/**
 * Optional bridge that records {@link IdentityAuditEvent}s through the existing
 * {@code tenant-audit} API.
 *
 * <p>Only registered when {@code TenantAuditService} is on the classpath and a bean exists (see
 * the conditional nested configuration in the identity auto-configuration). The tenant audit
 * store is tenant-scoped, so the entry is written with {@code TenantContext} bound to the event's
 * tenant: if the publishing thread already has that tenant bound it is used directly, otherwise
 * the tenant is loaded through {@link TenantDetailsLoader}. If neither is possible the entry is
 * logged and skipped rather than written to the wrong tenant schema.
 */
public class TenantAuditIdentityAuditListener {

    private static final Logger log = LoggerFactory.getLogger(TenantAuditIdentityAuditListener.class);

    private final TenantAuditService auditService;
    private final ObjectProvider<TenantDetailsLoader> tenantDetailsLoaderProvider;

    public TenantAuditIdentityAuditListener(TenantAuditService auditService,
                                            ObjectProvider<TenantDetailsLoader> tenantDetailsLoaderProvider) {
        this.auditService = Objects.requireNonNull(auditService, "auditService must not be null");
        this.tenantDetailsLoaderProvider = tenantDetailsLoaderProvider;
    }

    @EventListener
    public void onIdentityAudit(IdentityAuditEvent event) {
        if (event == null) {
            return;
        }
        String tenantId = event.getTenantId();
        AuditEntry entry = toAuditEntry(event);
        try {
            TenantContext.get()
                    .filter(bound -> bound.tenantId().equals(tenantId))
                    .ifPresentOrElse(
                            bound -> auditService.log(entry),
                            () -> recordUsingLoader(tenantId, entry));
        } catch (RuntimeException e) {
            // Auditing must never break the security operation that already succeeded.
            log.warn("Failed to record identity audit event {} for tenant '{}'",
                    event.getAction(), tenantId, e);
        }
    }

    private void recordUsingLoader(String tenantId, AuditEntry entry) {
        TenantDetailsLoader loader = tenantDetailsLoaderProvider != null
                ? tenantDetailsLoaderProvider.getIfAvailable() : null;
        if (loader == null) {
            log.warn("No TenantContext bound and no TenantDetailsLoader available — "
                    + "identity audit event for tenant '{}' was not persisted", tenantId);
            return;
        }
        TenantDetails tenant;
        try {
            tenant = loader.load(tenantId);
        } catch (RuntimeException e) {
            log.warn("Could not load tenant '{}' to persist identity audit event", tenantId, e);
            return;
        }
        TenantContextTemplate.run(tenant, () -> auditService.log(entry));
    }

    private static AuditEntry toAuditEntry(IdentityAuditEvent event) {
        return AuditEntry.builder(event.getTenantId(), mapAction(event.getAction()))
                .actor(event.getActor())
                .resourceType(event.getResourceType() != null ? event.getResourceType() : "Identity")
                .resourceId(event.getResourceId())
                .description(event.getDescription() != null
                        ? event.getDescription()
                        : event.getAction().name())
                .severity(severity(event.getAction()))
                .build();
    }

    private static AuditAction mapAction(IdentityAuditAction action) {
        return switch (action) {
            case API_KEY_CREATED, API_KEY_ROTATED -> AuditAction.API_KEY_CREATED;
            case API_KEY_REVOKED -> AuditAction.API_KEY_REVOKED;
            case SESSION_REVOKED, SESSION_REVOKED_FOR_USER, SESSION_REVOKED_FOR_TENANT -> AuditAction.LOGOUT;
            case MFA_ENROLLED, MFA_CONFIRMED, MFA_DISABLED, MFA_REQUIREMENT_CHANGED -> AuditAction.UPDATE;
            case IDENTITY_PROVIDER_CONFIGURED, IDENTITY_PROVIDER_REMOVED -> AuditAction.SETTINGS_CHANGED;
        };
    }

    private static AuditSeverity severity(IdentityAuditAction action) {
        return switch (action) {
            case API_KEY_REVOKED, SESSION_REVOKED, SESSION_REVOKED_FOR_USER, SESSION_REVOKED_FOR_TENANT ->
                    AuditSeverity.WARNING;
            default -> AuditSeverity.INFO;
        };
    }
}

package com.holonplatform.multitenant.audit.internal;

import com.holonplatform.multitenant.audit.AuditEntry;
import com.holonplatform.multitenant.audit.CriticalAuditNotifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Default {@link CriticalAuditNotifier}: writes every CRITICAL audit entry to the application
 * log at ERROR level so it is picked up by whatever log-based alerting the deployment already
 * has. Applications with a pager/SIEM integration replace this bean with their own notifier.
 *
 * @since 1.1.0
 */
public class LoggingCriticalAuditNotifier implements CriticalAuditNotifier {

    private static final Logger log = LoggerFactory.getLogger(LoggingCriticalAuditNotifier.class);

    @Override
    public void onCriticalEntry(AuditEntry entry) {
        log.error("CRITICAL audit event tenant='{}' action='{}' actor='{}' resource='{}:{}' ip='{}': {}",
                entry.getTenantId(), entry.getAction(), entry.getActor(),
                entry.getResourceType(), entry.getResourceId(), entry.getIpAddress(),
                entry.getDescription());
    }
}

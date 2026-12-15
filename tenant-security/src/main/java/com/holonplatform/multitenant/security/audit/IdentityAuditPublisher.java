package com.holonplatform.multitenant.security.audit;

/**
 * Publisher abstraction for identity-platform audit events.
 *
 * <p>A separate interface (rather than calling {@code ApplicationEventPublisher} directly) keeps
 * services unit-testable and gives applications one bean to replace if they want to route identity
 * audit entries somewhere other than Spring events.
 */
@FunctionalInterface
public interface IdentityAuditPublisher {

    void publish(IdentityAuditEvent event);

    default void publish(String tenantId, IdentityAuditAction action, String actor,
                         String resourceType, String resourceId, String description) {
        publish(new IdentityAuditEvent(this, tenantId, action, actor, resourceType, resourceId, description));
    }
}

package com.holonplatform.multitenant.security.audit;

import org.springframework.context.ApplicationEventPublisher;

import java.util.Objects;

/**
 * Default {@link IdentityAuditPublisher}: publishes an {@link IdentityAuditEvent} through Spring's
 * {@link ApplicationEventPublisher}.
 */
public class ApplicationEventIdentityAuditPublisher implements IdentityAuditPublisher {

    private final ApplicationEventPublisher eventPublisher;

    public ApplicationEventIdentityAuditPublisher(ApplicationEventPublisher eventPublisher) {
        this.eventPublisher = Objects.requireNonNull(eventPublisher, "eventPublisher must not be null");
    }

    @Override
    public void publish(IdentityAuditEvent event) {
        if (event != null) {
            eventPublisher.publishEvent(event);
        }
    }
}

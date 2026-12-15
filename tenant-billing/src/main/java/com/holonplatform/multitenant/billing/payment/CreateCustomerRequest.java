package com.holonplatform.multitenant.billing.payment;

import java.util.Objects;

/**
 * Request to create a provider-side customer record for a tenant.
 *
 * @param tenantId owning tenant; also the gateway-side idempotency key within a provider
 * @param email    customer contact email, may be null
 * @param name     customer display name, may be null
 */
public record CreateCustomerRequest(String tenantId, String email, String name) {

    public CreateCustomerRequest {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        if (tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId must not be blank");
        }
    }
}

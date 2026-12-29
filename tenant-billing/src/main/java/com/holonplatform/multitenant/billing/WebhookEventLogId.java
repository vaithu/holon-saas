package com.holonplatform.multitenant.billing;

import java.io.Serializable;
import java.util.Objects;

/**
 * Composite primary key of {@link WebhookEventLog}: one row per (tenant, eventLogId).
 *
 * <p>The operator tables hold every tenant's rows in one platform schema, and the natural id
 * alone is not unique across tenants: invoice numbers come from a per-tenant sequence, so two
 * tenants both have {@code INV-000001}, and every id derived from one (receipt, plan upgrade,
 * refund) inherits that. The tenant therefore belongs in the key, exactly as the platform DDL
 * declares it.
 */
public class WebhookEventLogId implements Serializable {

    private static final long serialVersionUID = 1L;

    private String eventLogId;
    private String tenantId;

    /** Required by JPA. */
    public WebhookEventLogId() {
    }

    public WebhookEventLogId(String eventLogId, String tenantId) {
        this.eventLogId = eventLogId;
        this.tenantId = tenantId;
    }

    public String getEventLogId() {
        return eventLogId;
    }

    public void setEventLogId(String eventLogId) {
        this.eventLogId = eventLogId;
    }

    public String getTenantId() {
        return tenantId;
    }

    public void setTenantId(String tenantId) {
        this.tenantId = tenantId;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof WebhookEventLogId that)) {
            return false;
        }
        return Objects.equals(eventLogId, that.eventLogId) && Objects.equals(tenantId, that.tenantId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(eventLogId, tenantId);
    }
}

package com.holonplatform.multitenant.quotas.exception;

/**
 * Thrown when the shared quota usage counter store cannot be used (unreachable database, missing
 * {@code tenant_quota_usage} table, failed conditional update).
 *
 * <p>Unchecked, and fatal for the reservation: the caller's operation is refused. A quota check
 * that cannot be answered must fail closed — treating an unreachable counter as "usage 0" would
 * hand out an unlimited quota for as long as the database is having trouble.
 *
 * @since 1.1.0
 */
public class QuotaStoreException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String tenantId;
    private final String quotaKey;

    public QuotaStoreException(String tenantId, String quotaKey, String message, Throwable cause) {
        super(message, cause);
        this.tenantId = tenantId;
        this.quotaKey = quotaKey;
    }

    /** The tenant whose reservation failed. */
    public String getTenantId() {
        return tenantId;
    }

    /** The quota key whose reservation failed. */
    public String getQuotaKey() {
        return quotaKey;
    }
}

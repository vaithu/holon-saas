package com.holonplatform.multitenant.billing.metering;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.billing.TenantBillingException;
import com.holonplatform.multitenant.billing.UsageRecord;
import com.holonplatform.multitenant.billing.internal.DatastoreConstraintUtils;
import com.holonplatform.multitenant.billing.internal.UsageRecordDatastoreHelper;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;

import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Records and queries metered usage for a tenant.
 *
 * <h2>Idempotent ingestion</h2>
 * <p>A record carrying an {@code idempotencyKey} is stored at most once per tenant: replaying
 * the same key returns the stored record, so an at-least-once producer cannot double-count.
 * Reusing a key with a different metric or quantity is refused rather than silently accepted —
 * that would mean two different facts collided on one key.
 *
 * <p>Usage is stored in the tenant schema; every method validates the supplied tenant against
 * the bound {@link TenantContext}.
 *
 * <h2>Authorization</h2>
 * <p>Ingestion ({@link #record(UsageRecord)}) is a billing write and carries
 * {@code @RequiresPermission({"BILLING_MANAGE", "ADMIN"})} so a member cannot inflate or fabricate
 * billable usage. Background producers (batch collectors, scheduled meters) have no human principal
 * and must run inside {@link com.holonplatform.multitenant.permissions.SystemPermissionContext}.</p>
 */
public class UsageMeteringService {

    private final UsageRecordDatastoreHelper usageHelper;
    private final TransactionTemplate transactionTemplate;

    public UsageMeteringService(UsageRecordDatastoreHelper usageHelper,
            TransactionTemplate transactionTemplate) {
        this.usageHelper = Objects.requireNonNull(usageHelper, "usageHelper must not be null");
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * Records one usage event.
     *
     * @param record usage record to store; must not be null, with a non-blank tenant, metric and
     *               id and a non-negative quantity
     * @return the stored (or previously stored) record
     * @throws TenantBillingException on a mismatched tenant, an idempotency-key collision with
     *                               different content, or a persistence failure
     */
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public UsageRecord record(UsageRecord record) {
        Objects.requireNonNull(record, "record must not be null");
        String tenantId = record.tenantId();
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("usage record tenantId must not be blank");
        }
        TenantContext.requireMatchingTenant(tenantId);
        if (record.usageId() == null || record.usageId().isBlank()) {
            throw new IllegalArgumentException("usageId must not be blank");
        }
        if (record.metric() == null || record.metric().isBlank()) {
            throw new IllegalArgumentException("metric must not be blank");
        }
        if (record.quantity() == null || record.quantity().signum() < 0) {
            throw new IllegalArgumentException("quantity must not be null or negative");
        }
        if (record.occurredAt() == null || record.recordedAt() == null) {
            throw new IllegalArgumentException("occurredAt and recordedAt must not be null");
        }
        String key = record.idempotencyKey();
        if (key != null && !key.isBlank()) {
            Optional<UsageRecord> existing = usageHelper.findByIdempotencyKey(tenantId, key);
            if (existing.isPresent()) {
                return verifySameRecord(existing.get(), record);
            }
        }
        return inTransaction(() -> {
            try {
                return usageHelper.insert(record);
            } catch (RuntimeException ex) {
                if (key != null && !key.isBlank() && DatastoreConstraintUtils.isConstraintViolation(ex)) {
                    Optional<UsageRecord> raced = usageHelper.findByIdempotencyKey(tenantId, key);
                    if (raced.isPresent()) {
                        return verifySameRecord(raced.get(), record);
                    }
                }
                throw ex;
            }
        });
    }

    private static UsageRecord verifySameRecord(UsageRecord existing, UsageRecord incoming) {
        if (!existing.metric().equals(incoming.metric())
                || existing.quantity().compareTo(incoming.quantity()) != 0) {
            throw new TenantBillingException(incoming.tenantId(),
                    "Usage idempotency key '" + incoming.idempotencyKey()
                            + "' was already used for a different metric or quantity; refusing to overwrite it");
        }
        return existing;
    }

    /**
     * Returns a page of usage records in {@code [from, to)}, oldest first.
     */
    public List<UsageRecord> findUsage(String tenantId, Instant from, Instant to, int offset, int limit) {
        requireTenant(tenantId);
        validateRange(from, to);
        if (offset < 0) {
            throw new IllegalArgumentException("offset must not be negative");
        }
        if (limit <= 0) {
            throw new IllegalArgumentException("limit must be greater than zero");
        }
        return usageHelper.findByRange(tenantId, from, to, offset, limit);
    }

    /** Counts usage records in {@code [from, to)}. */
    public long countUsage(String tenantId, Instant from, Instant to) {
        requireTenant(tenantId);
        validateRange(from, to);
        return usageHelper.countByRange(tenantId, from, to);
    }

    private static void validateRange(Instant from, Instant to) {
        Objects.requireNonNull(from, "from must not be null");
        Objects.requireNonNull(to, "to must not be null");
        if (!to.isAfter(from)) {
            throw new IllegalArgumentException("to must be after from");
        }
    }

    private static void requireTenant(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        if (tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId must not be blank");
        }
        TenantContext.requireMatchingTenant(tenantId);
    }

    private <T> T inTransaction(Supplier<T> action) {
        if (transactionTemplate == null) {
            return action.get();
        }
        return transactionTemplate.execute(status -> action.get());
    }
}

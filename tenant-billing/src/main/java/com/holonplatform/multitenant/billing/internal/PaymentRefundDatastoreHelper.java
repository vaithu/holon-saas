package com.holonplatform.multitenant.billing.internal;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.core.datastore.beans.BeanDatastoreHelper;
import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.multitenant.billing.PaymentRefund;
import com.holonplatform.multitenant.billing.PaymentRefundProperties;
import com.holonplatform.multitenant.billing.PaymentRefundStatus;
import com.holonplatform.multitenant.config.TenantCoreBeanPropertyFix;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Holon Datastore helper for recorded refunds.
 *
 * <p>{@link #complete(PaymentRefund, PaymentRefundStatus, String, String, String, Instant)} is a
 * compare-and-set on {@code status = REQUESTED}: the gateway's answer is written once, and a
 * replayed answer cannot move a refund that already carries one.
 */
public class PaymentRefundDatastoreHelper {

    private final BeanDatastoreHelper<PaymentRefund> helper;

    public PaymentRefundDatastoreHelper(Datastore datastore) {
        Objects.requireNonNull(datastore, "datastore must not be null");
        TenantCoreBeanPropertyFix.ensureRegistered();
        this.helper = BeanDatastoreHelper.of(datastore, PaymentRefund.class);
    }

    public PaymentRefund insert(PaymentRefund refund) {
        Objects.requireNonNull(refund, "refund must not be null");
        return helper.insert(refund).getResult().orElse(refund);
    }

    public Optional<PaymentRefund> findById(String refundId) {
        Objects.requireNonNull(refundId, "refundId must not be null");
        try (Stream<PaymentRefund> results = helper.findTop(1,
                QueryFilter.eq(PaymentRefundProperties.REFUND_ID, refundId)
                        // Refund ids are derived from the invoice id, which repeats across tenants.
                        .and(QueryFilter.eq(PaymentRefundProperties.TENANT_ID,
                                BillingTenantScope.requireCurrentTenantId("read a refund"))))) {
            return results.findFirst();
        }
    }

    /** The refund a tenant asked for under this idempotency key, if it was already requested. */
    public Optional<PaymentRefund> findByIdempotencyKey(String tenantId, String idempotencyKey) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey must not be null");
        try (Stream<PaymentRefund> results = helper.findTop(1,
                QueryFilter.eq(PaymentRefundProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(PaymentRefundProperties.IDEMPOTENCY_KEY, idempotencyKey)))) {
            return results.findFirst();
        }
    }

    /** Every refund of one invoice of one tenant, in the order they were requested. */
    public List<PaymentRefund> findByInvoiceId(String tenantId, String invoiceId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        try (Stream<PaymentRefund> results = helper.findAll(
                QueryFilter.eq(PaymentRefundProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(PaymentRefundProperties.INVOICE_ID, invoiceId)),
                PaymentRefundProperties.SEQUENCE.asc())) {
            return results.toList();
        }
    }

    /** One page of the tenant's refunds, newest request first, with the paging applied in the query. */
    public List<PaymentRefund> findByTenant(String tenantId, int offset, int limit) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        try (Stream<PaymentRefund> results = helper.findSlice(limit, offset,
                QueryFilter.eq(PaymentRefundProperties.TENANT_ID, tenantId),
                PaymentRefundProperties.REQUESTED_AT.desc())) {
            return results.toList();
        }
    }

    public long countByTenant(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return helper.count(QueryFilter.eq(PaymentRefundProperties.TENANT_ID, tenantId));
    }

    public long countByInvoiceId(String tenantId, String invoiceId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        return helper.count(QueryFilter.eq(PaymentRefundProperties.TENANT_ID, tenantId)
                .and(QueryFilter.eq(PaymentRefundProperties.INVOICE_ID, invoiceId)));
    }

    /**
     * Writes the gateway's answer to a refund that is still {@code REQUESTED}.
     *
     * @param refund            the refund as it was read; must not be null
     * @param status            the answer; must not be null
     * @param providerRefundRef the provider's reference for the refund, or null
     * @param failureCode       short failure code, or null
     * @param message           what the gateway said, or null
     * @param processedAt       when it answered; must not be null
     * @return the number of rows updated - {@code 0} when the refund was no longer requested
     */
    public long complete(PaymentRefund refund, PaymentRefundStatus status, String providerRefundRef,
            String failureCode, String message, Instant processedAt) {
        Objects.requireNonNull(refund, "refund must not be null");
        Objects.requireNonNull(status, "status must not be null");
        Objects.requireNonNull(processedAt, "processedAt must not be null");
        return helper.bulkUpdate(
                        QueryFilter.eq(PaymentRefundProperties.REFUND_ID, refund.refundId())
                                // The row was read for this tenant; the predicate keeps the
                                // compare-and-set from touching a same-id refund of another tenant.
                                .and(QueryFilter.eq(PaymentRefundProperties.TENANT_ID, refund.tenantId()))
                                .and(QueryFilter.eq(PaymentRefundProperties.STATUS, PaymentRefundStatus.REQUESTED)))
                // Typed properties: the by-name overload binds a String, which Hibernate rejects
                // against the @Enumerated status field.
                .set(PaymentRefundProperties.STATUS, status)
                .set(PaymentRefundProperties.PROVIDER_REFUND_REF, providerRefundRef)
                .set(PaymentRefundProperties.FAILURE_CODE, failureCode)
                .set(PaymentRefundProperties.MESSAGE, message)
                .set(PaymentRefundProperties.PROCESSED_AT, processedAt)
                .execute()
                .getAffectedCount();
    }

    public long deleteByTenantId(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return helper.bulkDelete(QueryFilter.eq(PaymentRefundProperties.TENANT_ID, tenantId))
                .getAffectedCount();
    }
}

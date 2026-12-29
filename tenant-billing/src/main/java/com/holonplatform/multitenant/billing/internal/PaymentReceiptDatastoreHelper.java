package com.holonplatform.multitenant.billing.internal;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.core.datastore.beans.BeanDatastoreHelper;
import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.multitenant.billing.PaymentReceipt;
import com.holonplatform.multitenant.billing.PaymentReceiptProperties;
import com.holonplatform.multitenant.config.TenantCoreBeanPropertyFix;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Holon Datastore helper for payment receipts.
 *
 * <p>Receipts are written once and never updated: there is no update method here on purpose, so
 * nothing in the module can rewrite the record of a payment that already happened.
 */
public class PaymentReceiptDatastoreHelper {

    private final BeanDatastoreHelper<PaymentReceipt> helper;

    public PaymentReceiptDatastoreHelper(Datastore datastore) {
        Objects.requireNonNull(datastore, "datastore must not be null");
        TenantCoreBeanPropertyFix.ensureRegistered();
        this.helper = BeanDatastoreHelper.of(datastore, PaymentReceipt.class);
    }

    public PaymentReceipt insert(PaymentReceipt receipt) {
        Objects.requireNonNull(receipt, "receipt must not be null");
        return helper.insert(receipt).getResult().orElse(receipt);
    }

    public Optional<PaymentReceipt> findById(String receiptId) {
        Objects.requireNonNull(receiptId, "receiptId must not be null");
        try (Stream<PaymentReceipt> results = helper.findTop(1,
                QueryFilter.eq(PaymentReceiptProperties.RECEIPT_ID, receiptId)
                        // Receipt ids are derived from the invoice id, which repeats across tenants.
                        .and(QueryFilter.eq(PaymentReceiptProperties.TENANT_ID,
                                BillingTenantScope.requireCurrentTenantId("read a payment receipt"))))) {
            return results.findFirst();
        }
    }

    /** The receipt of one invoice of one tenant, if it was issued. */
    public Optional<PaymentReceipt> findByInvoiceId(String tenantId, String invoiceId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        try (Stream<PaymentReceipt> results = helper.findTop(1,
                QueryFilter.eq(PaymentReceiptProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(PaymentReceiptProperties.INVOICE_ID, invoiceId)))) {
            return results.findFirst();
        }
    }

    /** One page of the tenant's receipts, newest payment first, with the paging applied in the query. */
    public List<PaymentReceipt> findByTenant(String tenantId, int offset, int limit) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        try (Stream<PaymentReceipt> results = helper.findSlice(limit, offset,
                QueryFilter.eq(PaymentReceiptProperties.TENANT_ID, tenantId),
                PaymentReceiptProperties.PAID_AT.desc())) {
            return results.toList();
        }
    }

    public long countByTenant(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return helper.count(QueryFilter.eq(PaymentReceiptProperties.TENANT_ID, tenantId));
    }

    public long deleteByTenantId(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return helper.bulkDelete(QueryFilter.eq(PaymentReceiptProperties.TENANT_ID, tenantId))
                .getAffectedCount();
    }
}

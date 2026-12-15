package com.holonplatform.multitenant.billing.internal;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.core.datastore.beans.BeanDatastoreHelper;
import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.multitenant.billing.InvoiceLineItem;
import com.holonplatform.multitenant.billing.InvoiceLineItemProperties;
import com.holonplatform.multitenant.config.TenantCoreBeanPropertyFix;

import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Holon Datastore helper for invoice line items. Line items are append-only.
 */
public class InvoiceLineItemDatastoreHelper {

    private final BeanDatastoreHelper<InvoiceLineItem> helper;

    public InvoiceLineItemDatastoreHelper(Datastore datastore) {
        Objects.requireNonNull(datastore, "datastore must not be null");
        TenantCoreBeanPropertyFix.ensureRegistered();
        this.helper = BeanDatastoreHelper.of(datastore, InvoiceLineItem.class);
    }

    public InvoiceLineItem insert(InvoiceLineItem lineItem) {
        Objects.requireNonNull(lineItem, "lineItem must not be null");
        return helper.insert(lineItem).getResult().orElse(lineItem);
    }

    /** Returns the line items of one invoice in display order. */
    public List<InvoiceLineItem> findByInvoiceId(String tenantId, String invoiceId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        try (Stream<InvoiceLineItem> results = helper.findAll(
                QueryFilter.eq(InvoiceLineItemProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(InvoiceLineItemProperties.INVOICE_ID, invoiceId)),
                InvoiceLineItemProperties.LINE_NUMBER.asc())) {
            return results.toList();
        }
    }

    public long deleteByTenantId(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return helper.bulkDelete(QueryFilter.eq(InvoiceLineItemProperties.TENANT_ID, tenantId))
                .getAffectedCount();
    }
}

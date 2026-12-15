package com.holonplatform.multitenant.billing.internal;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.core.datastore.beans.BeanBulkUpdate;
import com.holonplatform.core.datastore.beans.BeanDatastoreHelper;
import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.multitenant.billing.PaymentProfile;
import com.holonplatform.multitenant.billing.PaymentProfileProperties;
import com.holonplatform.multitenant.config.TenantCoreBeanPropertyFix;

import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Holon Datastore helper for the tenant payment profile (provider customer + default payment
 * method references).
 */
public class PaymentProfileDatastoreHelper {

    private final BeanDatastoreHelper<PaymentProfile> helper;

    public PaymentProfileDatastoreHelper(Datastore datastore) {
        Objects.requireNonNull(datastore, "datastore must not be null");
        TenantCoreBeanPropertyFix.ensureRegistered();
        this.helper = BeanDatastoreHelper.of(datastore, PaymentProfile.class);
    }

    public PaymentProfile insert(PaymentProfile profile) {
        Objects.requireNonNull(profile, "profile must not be null");
        return helper.insert(profile).getResult().orElse(profile);
    }

    public Optional<PaymentProfile> findByTenantId(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        try (Stream<PaymentProfile> results = helper.findTop(1,
                QueryFilter.eq(PaymentProfileProperties.TENANT_ID, tenantId))) {
            return results.findFirst();
        }
    }

    /**
     * Updates the mutable provider references of an existing profile row.
     *
     * @return affected rows — {@code 0} when the profile row does not exist
     */
    public long update(PaymentProfile profile) {
        Objects.requireNonNull(profile, "profile must not be null");
        BeanBulkUpdate<PaymentProfile> update = helper.bulkUpdate(
                QueryFilter.eq(PaymentProfileProperties.TENANT_ID, profile.tenantId()));
        update.set(PaymentProfileProperties.PROVIDER_ID, profile.providerId());
        update.set(PaymentProfileProperties.CUSTOMER_REF, profile.customerRef());
        if (profile.paymentMethodRef() != null) {
            update.set(PaymentProfileProperties.PAYMENT_METHOD_REF, profile.paymentMethodRef());
        }
        if (profile.methodType() != null) {
            update.set(PaymentProfileProperties.METHOD_TYPE, profile.methodType());
        }
        if (profile.last4() != null) {
            update.set(PaymentProfileProperties.LAST4, profile.last4());
        }
        if (profile.expMonth() != null) {
            update.set(PaymentProfileProperties.EXP_MONTH, profile.expMonth());
        }
        if (profile.expYear() != null) {
            update.set(PaymentProfileProperties.EXP_YEAR, profile.expYear());
        }
        update.set(PaymentProfileProperties.UPDATED_AT, profile.updatedAt());
        return update.execute().getAffectedCount();
    }

    public long deleteByTenantId(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return helper.bulkDelete(QueryFilter.eq(PaymentProfileProperties.TENANT_ID, tenantId))
                .getAffectedCount();
    }
}

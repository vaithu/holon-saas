package com.holonplatform.multitenant.security.session.internal;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.core.datastore.beans.BeanDatastoreHelper;
import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.multitenant.config.TenantCoreBeanPropertyFix;

import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Holon Datastore helper for {@link TenantSessionEntity}.
 */
public class TenantSessionDatastoreHelper {

    private final BeanDatastoreHelper<TenantSessionEntity> helper;

    public TenantSessionDatastoreHelper(Datastore datastore) {
        TenantCoreBeanPropertyFix.ensureRegistered();
        this.helper = BeanDatastoreHelper.of(datastore, TenantSessionEntity.class);
    }

    public Optional<TenantSessionEntity> findBySessionId(String sessionId) {
        try (Stream<TenantSessionEntity> results = helper.findTop(1,
                QueryFilter.eq(TenantSessionProperties.SESSION_ID, sessionId))) {
            return results.findFirst();
        }
    }

    public List<TenantSessionEntity> findByTenantAndUser(String tenantId, String userId) {
        try (Stream<TenantSessionEntity> results = helper.findAll(
                QueryFilter.eq(TenantSessionProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(TenantSessionProperties.USER_ID, userId)))) {
            return results.toList();
        }
    }

    public List<TenantSessionEntity> findByTenant(String tenantId) {
        try (Stream<TenantSessionEntity> results = helper.findAll(
                QueryFilter.eq(TenantSessionProperties.TENANT_ID, tenantId))) {
            return results.toList();
        }
    }

    public TenantSessionEntity insert(TenantSessionEntity entity) {
        return helper.insert(entity).getResult().orElse(entity);
    }

    public void update(TenantSessionEntity entity) {
        helper.update(entity);
    }
}

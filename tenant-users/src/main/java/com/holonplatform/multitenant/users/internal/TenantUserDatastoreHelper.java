package com.holonplatform.multitenant.users.internal;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.core.datastore.beans.BeanDatastoreHelper;
import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.multitenant.config.TenantCoreBeanPropertyFix;
import com.holonplatform.multitenant.users.TenantRole;
import com.holonplatform.multitenant.users.TenantUser;
import com.holonplatform.multitenant.users.TenantUserProperties;
import com.holonplatform.multitenant.users.TenantUserStatus;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Holon Datastore-based helper for {@link TenantUser} persistence.
 *
 * <p>Wraps Holon's BeanDatastoreHelper for type-safe query operations on tenant users with
 * role and status filtering using Holon's Properties Model.
 *
 * <p>Registered explicitly as a {@code @Bean} by
 * {@link com.holonplatform.multitenant.users.config.TenantUserAutoConfiguration} rather than
 * {@code @Component}-scanned — this class lives in an internal package outside any consuming
 * application's own base package, so component-scanning would never find it.
 */
public class TenantUserDatastoreHelper {

    private final BeanDatastoreHelper<TenantUser> helper;

    public TenantUserDatastoreHelper(Datastore datastore) {
        // Must run BEFORE BeanDatastoreHelper.of introspects TenantUser: Holon's
        // BeanIntrospector caches each class's PropertySet on first use, so if the
        // computed isActive() getter (property "active") and the synthetic Map
        // "attributes.empty" sub-property are not excluded here, they leak permanently
        // into generated HQL (Hibernate: "Could not resolve attribute 'active'").
        TenantCoreBeanPropertyFix.ensureRegistered();
        this.helper = BeanDatastoreHelper.of(datastore, TenantUser.class);
    }

    public TenantUser save(TenantUser user) {
        // Deliberately BeanDatastoreHelper#save (upsert: insert if new, update if the entity
        // already has an assigned id), NOT #insert. invite() calls this with a brand-new
        // TenantUser (no id yet — insert is correct), but activate()/suspend()/remove()/
        // changeRole()/recordLogin() all first load an EXISTING TenantUser (already has a
        // real, DB-assigned id) then mutate one field and call this same method — #insert()
        // on an already-persisted, detached entity throws
        // "jakarta.persistence.EntityExistsException: Detached entity passed to persist".
        return helper.save(user).getResult().orElse(user);
    }

    public Optional<TenantUser> findById(String userId, String tenantId) {
        return helper.findTop(1,
                QueryFilter.eq(TenantUserProperties.USER_ID, userId)
                        .and(QueryFilter.eq(TenantUserProperties.TENANT_ID, tenantId)))
                .findFirst();
    }

    /**
     * Finds a membership by tenant and email, case-insensitively. Emails are lowercased on save
     * (see {@code DatabaseTenantUserService}), so the lookup normalises the supplied value before
     * comparing it to the stored column.
     */
    public Optional<TenantUser> findByTenantIdAndEmailIgnoreCase(String tenantId, String email) {
        String normalized = email == null ? null : email.trim().toLowerCase(Locale.ROOT);
        return helper.findTop(1,
                QueryFilter.eq(TenantUserProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(TenantUserProperties.EMAIL, normalized)))
                .findFirst();
    }

    public List<TenantUser> findByTenantId(String tenantId) {
        return helper.findAll(QueryFilter.eq(TenantUserProperties.TENANT_ID, tenantId),
                TenantUserProperties.CREATED_AT.asc()).toList();
    }

    /**
     * Finds every membership of a tenant with the given role. The role is bound as the enum
     * (see {@link TenantUserProperties#ROLE}) — binding its name as a String makes Hibernate
     * reject the query parameter against the {@code @Enumerated} field.
     */
    public List<TenantUser> findByTenantIdAndRole(String tenantId, TenantRole role) {
        return helper.findAll(
                QueryFilter.eq(TenantUserProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(TenantUserProperties.ROLE, role)),
                TenantUserProperties.CREATED_AT.asc()
        ).toList();
    }

    public List<TenantUser> findByTenantIdAndStatus(String tenantId, TenantUserStatus status) {
        return helper.findAll(
                QueryFilter.eq(TenantUserProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(TenantUserProperties.STATUS, status)),
                TenantUserProperties.CREATED_AT.asc()
        ).toList();
    }

    public long countByTenantId(String tenantId) {
        return helper.count(QueryFilter.eq(TenantUserProperties.TENANT_ID, tenantId));
    }

    public long countByTenantIdAndStatus(String tenantId, TenantUserStatus status) {
        return helper.count(
                QueryFilter.eq(TenantUserProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(TenantUserProperties.STATUS, status))
        );
    }

    public long countByTenantIdAndRole(String tenantId, TenantRole role) {
        return helper.count(
                QueryFilter.eq(TenantUserProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(TenantUserProperties.ROLE, role))
        );
    }

    /**
     * Hard-deletes every membership row for a tenant in one bulk statement and returns the number
     * of deleted rows.
     */
    public long deleteByTenantId(String tenantId) {
        return helper.bulkDelete(QueryFilter.eq(TenantUserProperties.TENANT_ID, tenantId))
                .getAffectedCount();
    }
}


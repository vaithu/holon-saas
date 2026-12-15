package com.holonplatform.multitenant.audit.internal;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.core.datastore.beans.BeanDatastoreHelper;
import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.multitenant.audit.AuditAction;
import com.holonplatform.multitenant.audit.AuditEntry;
import com.holonplatform.multitenant.audit.AuditEntryProperties;
import com.holonplatform.multitenant.audit.AuditSeverity;
import com.holonplatform.multitenant.config.TenantCoreBeanPropertyFix;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Holon Datastore-based helper for {@link AuditEntry} persistence.
 *
 * <p>Wraps Holon's BeanDatastoreHelper for type-safe query operations on audit entries with
 * tenant isolation and filtering by action and severity.
 *
 * <p>Registered explicitly as a {@code @Bean} by
 * {@link com.holonplatform.multitenant.audit.config.TenantAuditAutoConfiguration} rather than
 * {@code @Component}-scanned — this class lives in an internal package outside any consuming
 * application's own base package, so component-scanning would never find it.
 *
 * <h2>Write / erase semantics</h2>
 * <ul>
 *   <li>{@link #save(AuditEntry)} is an <em>insert</em>, not an upsert: audit rows are
 *       append-only and can never be updated. (Before this was a plain insert already, which
 *       is what we want — the method name is kept for API compatibility.)</li>
 *   <li>Reads are paginated in the query ({@code LIMIT}/{@code OFFSET}), never in Java — the
 *       audit table is the one table that only ever grows.</li>
 *   <li>{@link #deleteByTenantId(String)} is a single bulk {@code DELETE} statement whose
 *       affected-row count is returned. It used to load the first row and delete that one,
 *       which left N-1 entries behind on every GDPR erasure.</li>
 * </ul>
 */
public class AuditEntryDatastoreHelper {

    private final BeanDatastoreHelper<AuditEntry> helper;

    public AuditEntryDatastoreHelper(Datastore datastore) {
        Objects.requireNonNull(datastore, "datastore must not be null");
        // Register the exclusion rule before Holon caches this entity's PropertySet, so
        // computed getters / synthetic Map "empty" sub-properties never leak into HQL.
        TenantCoreBeanPropertyFix.ensureRegistered();
        this.helper = BeanDatastoreHelper.of(datastore, AuditEntry.class);
    }

    /**
     * Insert an audit entry.
     *
     * @param entry the entry to insert; must not be null
     * @return the persisted entry as returned by the datastore
     */
    public AuditEntry save(AuditEntry entry) {
        Objects.requireNonNull(entry, "entry must not be null");
        return helper.insert(entry).getResult().orElse(entry);
    }

    /**
     * Find all audit entries for a tenant, ordered by creation time descending.
     *
     * @deprecated loads every row of the tenant into memory; use
     *             {@link #findByTenantIdOrderByCreatedAtDesc(String, int, int)} instead.
     */
    @Deprecated
    public List<AuditEntry> findByTenantIdOrderByCreatedAtDesc(String tenantId) {
        try (Stream<AuditEntry> results = helper.findAll(
                QueryFilter.eq(AuditEntryProperties.TENANT_ID, tenantId),
                AuditEntryProperties.CREATED_AT.desc())) {
            return results.toList();
        }
    }

    /**
     * Find a page of audit entries for a tenant, ordered by creation time descending.
     *
     * @param tenantId the tenant; must not be null
     * @param offset   zero-based start index, {@code >= 0}
     * @param limit    maximum rows to return, {@code > 0}
     * @return the requested page, never null
     */
    public List<AuditEntry> findByTenantIdOrderByCreatedAtDesc(String tenantId, int offset, int limit) {
        try (Stream<AuditEntry> results = helper.findSlice(limit, offset,
                QueryFilter.eq(AuditEntryProperties.TENANT_ID, tenantId),
                AuditEntryProperties.CREATED_AT.desc())) {
            return results.toList();
        }
    }

    /**
     * Find audit entries for a tenant filtered by action.
     *
     * @deprecated loads every matching row into memory; use
     *             {@link #findByTenantIdAndAction(String, AuditAction, int, int)} instead.
     */
    @Deprecated
    public List<AuditEntry> findByTenantIdAndAction(String tenantId, AuditAction action) {
        try (Stream<AuditEntry> results = helper.findAll(
                QueryFilter.eq(AuditEntryProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(AuditEntryProperties.ACTION, action)),
                AuditEntryProperties.CREATED_AT.desc())) {
            return results.toList();
        }
    }

    /**
     * Find a page of audit entries for a tenant filtered by action.
     *
     * @param tenantId the tenant; must not be null
     * @param action   the action filter; must not be null
     * @param offset   zero-based start index, {@code >= 0}
     * @param limit    maximum rows to return, {@code > 0}
     * @return the requested page, never null
     */
    public List<AuditEntry> findByTenantIdAndAction(String tenantId, AuditAction action,
                                                    int offset, int limit) {
        try (Stream<AuditEntry> results = helper.findSlice(limit, offset,
                QueryFilter.eq(AuditEntryProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(AuditEntryProperties.ACTION, action)),
                AuditEntryProperties.CREATED_AT.desc())) {
            return results.toList();
        }
    }

    /**
     * Find audit entries for a tenant filtered by severity.
     *
     * @deprecated loads every matching row into memory; use
     *             {@link #findByTenantIdAndSeverity(String, AuditSeverity, int, int)} instead.
     */
    @Deprecated
    public List<AuditEntry> findByTenantIdAndSeverity(String tenantId, AuditSeverity severity) {
        try (Stream<AuditEntry> results = helper.findAll(
                QueryFilter.eq(AuditEntryProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(AuditEntryProperties.SEVERITY, severity)),
                AuditEntryProperties.CREATED_AT.desc())) {
            return results.toList();
        }
    }

    /**
     * Find a page of audit entries for a tenant filtered by severity.
     *
     * <p>Backed by the {@code (tenant_id, severity)} index — see {@link AuditEntry}.
     *
     * @param tenantId the tenant; must not be null
     * @param severity the severity filter; must not be null
     * @param offset   zero-based start index, {@code >= 0}
     * @param limit    maximum rows to return, {@code > 0}
     * @return the requested page, never null
     */
    public List<AuditEntry> findByTenantIdAndSeverity(String tenantId, AuditSeverity severity,
                                                      int offset, int limit) {
        try (Stream<AuditEntry> results = helper.findSlice(limit, offset,
                QueryFilter.eq(AuditEntryProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(AuditEntryProperties.SEVERITY, severity)),
                AuditEntryProperties.CREATED_AT.desc())) {
            return results.toList();
        }
    }

    /**
     * Count audit entries for a specific tenant.
     */
    public long countByTenantId(String tenantId) {
        return helper.count(QueryFilter.eq(AuditEntryProperties.TENANT_ID, tenantId));
    }

    /**
     * Count audit entries for a tenant filtered by severity.
     */
    public long countByTenantIdAndSeverity(String tenantId, AuditSeverity severity) {
        return helper.count(
                QueryFilter.eq(AuditEntryProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(AuditEntryProperties.SEVERITY, severity))
        );
    }

    /**
     * Find the latest audit entry for a tenant.
     */
    public Optional<AuditEntry> findFirstByTenantIdOrderByCreatedAtDesc(String tenantId) {
        try (Stream<AuditEntry> results = helper.findTop(1,
                QueryFilter.eq(AuditEntryProperties.TENANT_ID, tenantId),
                AuditEntryProperties.CREATED_AT.desc())) {
            return results.findFirst();
        }
    }

    /**
     * Delete <em>all</em> audit entries for a specific tenant in a single bulk statement.
     *
     * @param tenantId the tenant whose entries are erased; must not be null
     * @return the number of rows actually deleted
     */
    public long deleteByTenantId(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return helper.bulkDelete(QueryFilter.eq(AuditEntryProperties.TENANT_ID, tenantId))
                .getAffectedCount();
    }

    /**
     * Delete every entry of a tenant recorded for one actor — the GDPR subject-erasure path.
     *
     * @param tenantId the tenant; must not be null
     * @param actor    exact actor identifier; must not be null
     * @return the number of rows actually deleted
     */
    public long deleteByTenantIdAndActor(String tenantId, String actor) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(actor, "actor must not be null");
        return helper.bulkDelete(
                QueryFilter.eq(AuditEntryProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(AuditEntryProperties.ACTOR, actor)))
                .getAffectedCount();
    }

    /**
     * Delete every entry of a tenant about one resource.
     *
     * @param tenantId     the tenant; must not be null
     * @param resourceType exact resource type; must not be null
     * @param resourceId   exact resource id; must not be null
     * @return the number of rows actually deleted
     */
    public long deleteByTenantIdAndResource(String tenantId, String resourceType, String resourceId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(resourceType, "resourceType must not be null");
        Objects.requireNonNull(resourceId, "resourceId must not be null");
        return helper.bulkDelete(
                QueryFilter.eq(AuditEntryProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.eq(AuditEntryProperties.RESOURCE_TYPE, resourceType))
                        .and(QueryFilter.eq(AuditEntryProperties.RESOURCE_ID, resourceId)))
                .getAffectedCount();
    }

    /**
     * Delete every entry of a tenant created strictly before {@code cutoff} — the retention path.
     * The returned count is the number of rows the {@code DELETE} actually removed, not a prior
     * {@code COUNT}.
     *
     * @param tenantId the tenant; must not be null
     * @param cutoff   exclusive upper bound on {@code createdAt}; must not be null
     * @return the number of rows actually deleted
     */
    public long deleteOlderThan(String tenantId, java.time.Instant cutoff) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        Objects.requireNonNull(cutoff, "cutoff must not be null");
        return helper.bulkDelete(
                QueryFilter.eq(AuditEntryProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.lt(AuditEntryProperties.CREATED_AT, cutoff)))
                .getAffectedCount();
    }

    /**
     * Returns the {@code entryHash} of the most recently written <em>hashed</em> entry of a
     * tenant, which is the value the next entry must chain on.
     *
     * <p>Filtering on {@code entryHash IS NOT NULL} rather than simply taking the newest row
     * keeps the chain extensible across an upgrade: a tenant whose newest row predates
     * hash-chaining still gets a chain anchored to its last hashed row (if any) instead of
     * every subsequent write failing or silently restarting from GENESIS.
     *
     * @param tenantId the tenant; must not be null
     * @return the latest chain head, or empty when the tenant has no hashed entry yet
     */
    public Optional<String> findLatestEntryHash(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        try (Stream<AuditEntry> results = helper.findTop(1,
                QueryFilter.eq(AuditEntryProperties.TENANT_ID, tenantId)
                        .and(QueryFilter.isNotNull(AuditEntryProperties.ENTRY_HASH)),
                AuditEntryProperties.ID.desc())) {
            return results.findFirst().map(AuditEntry::getEntryHash);
        }
    }

    /**
     * Returns one page of a tenant's entries ordered by id ascending — the order the hash chain
     * was built in (insertion order). Used by the integrity verifier, which pages instead of
     * loading an arbitrarily large audit table into memory.
     *
     * @param tenantId the tenant; must not be null
     * @param offset   zero-based start index, {@code >= 0}
     * @param limit    maximum rows to return, {@code > 0}
     * @return the requested page, never null
     */
    public List<AuditEntry> findPageForVerification(String tenantId, int offset, int limit) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        try (Stream<AuditEntry> results = helper.findSlice(limit, offset,
                QueryFilter.eq(AuditEntryProperties.TENANT_ID, tenantId),
                AuditEntryProperties.ID.asc())) {
            return results.toList();
        }
    }
}

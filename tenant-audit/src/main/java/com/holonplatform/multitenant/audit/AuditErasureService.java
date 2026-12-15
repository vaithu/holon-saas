package com.holonplatform.multitenant.audit;

/**
 * GDPR-style erasure of audit rows belonging to a data subject or a resource.
 *
 * <h2>Really deleting every matching row</h2>
 * <p>Each method issues one bulk {@code DELETE} whose affected-row count is returned; it never
 * counts first and deletes a single row. The audit entity's per-row {@code @PreRemove} guard
 * exists to stop accidental single-row deletions — bulk erasure is the one sanctioned path
 * through which rows disappear (and therefore bypasses that callback, as documented on
 * {@link AuditEntry}).
 *
 * <h2>Erasure leaves a marker</h2>
 * <p>After deleting the matching rows, one CRITICAL {@link AuditAction#DATA_DELETED} entry is
 * written with actor {@code "system"} describing what was erased. A subject whose actor id is
 * literally {@code "system"} therefore keeps that single marker row: the record of the erasure
 * itself is required by audit policy and is not the subject's data.
 *
 * <h2>Hash chain</h2>
 * <p>Removing rows from the middle of the log intentionally breaks the links of the surviving
 * entries that pointed at them; {@link AuditIntegrityService} will report those entries, which
 * is how an authorised erasure is distinguishable in the integrity report. Full-tenant erasure
 * ({@link #eraseAll(String)}) leaves an empty chain.
 *
 * @since 1.1.0
 */
public interface AuditErasureService {

    /**
     * Deletes every audit entry of the tenant whose {@code actor} is exactly {@code actor}.
     *
     * @param tenantId the tenant; must not be null
     * @param actor    the actor identifier; must not be blank
     * @return the number of rows actually deleted
     */
    long eraseActor(String tenantId, String actor);

    /**
     * Deletes every audit entry of the tenant about the given resource.
     *
     * @param tenantId     the tenant; must not be null
     * @param resourceType the resource type; must not be blank
     * @param resourceId   the resource id; must not be blank
     * @return the number of rows actually deleted
     */
    long eraseResource(String tenantId, String resourceType, String resourceId);

    /**
     * Deletes every audit entry of the tenant in one bulk statement.
     *
     * @param tenantId the tenant; must not be null
     * @return the number of rows actually deleted
     */
    long eraseAll(String tenantId);
}

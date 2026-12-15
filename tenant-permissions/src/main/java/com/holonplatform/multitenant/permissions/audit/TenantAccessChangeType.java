package com.holonplatform.multitenant.permissions.audit;

/**
 * Kinds of access-control change emitted by the permissions module.
 *
 * <p>The enum also carries user-membership change values so callers in the tenant-users module
 * (which already depends on tenant-permissions) can publish the same event type for user
 * role/suspension changes.
 */
public enum TenantAccessChangeType {

    PERMISSIONS_SET,
    PERMISSIONS_GRANTED,
    PERMISSIONS_REVOKED,
    PERMISSIONS_CLEARED,
    DEFAULT_PERMISSIONS_SEEDED,

    ROLE_CREATED,
    ROLE_DELETED,
    ROLE_OVERRIDE_CHANGED,
    ROLE_VIEW_RESET,
    ROLE_RESET,

    USER_ADDED,
    USER_REMOVED,
    USER_ROLE_CHANGED,
    USER_SUSPENDED,
    USER_ACTIVATED
}

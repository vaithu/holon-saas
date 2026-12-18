package com.holonplatform.multitenant.permissions.audit;

/**
 * Kinds of access-control change emitted by the permissions module.
 *
 * <p>The enum also carries user-membership change values so callers in the tenant-users module
 * (which already depends on tenant-permissions) can publish the same event type for user
 * role/suspension changes.
 *
 * <p>The {@code INVITATION_*} values describe the invitation itself, not a membership: at
 * {@code INVITATION_CREATED} and {@code INVITATION_REVOKED} no {@code TenantUser} exists yet, so
 * the subject is the invitee's email. They are deliberately distinct from {@code USER_ADDED} /
 * {@code USER_REMOVED}, which are reserved for changes to a membership that actually exists —
 * publishing those for invitations produced a second "user added" record for every acceptance
 * (the user service emits the real one) and made an invitation revocation look like a member
 * removal to the session-revocation listener.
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
    USER_ACTIVATED,

    /** A pending invitation was issued; the subject is the invitee's email. */
    INVITATION_CREATED,

    /** A pending invitation was accepted; the subject is the invitee's email. */
    INVITATION_ACCEPTED,

    /** A pending invitation was withdrawn before acceptance; the subject is the invitee's email. */
    INVITATION_REVOKED
}

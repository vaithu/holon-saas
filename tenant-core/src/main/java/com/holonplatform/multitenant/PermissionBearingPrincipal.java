package com.holonplatform.multitenant;

import java.util.Set;

/**
 * Implemented by authentication principals that carry their own granted permission names,
 * instead of resolving permissions from tenant membership roles.
 *
 * <p>Machine principals (for example an API key / service account) have no {@code tenant_users}
 * membership, so role-based permission resolution can never grant them anything. Declaring the
 * granted permissions on the principal itself lets permission-checking modules authorize those
 * principals without depending on the module that constructs them. This interface therefore
 * lives in {@code tenant-core} and uses only JDK types — no Spring Security or permission-module
 * types leak across the module boundary.
 *
 * <h2>Fail-closed contract</h2>
 * <p>A permission-bearing principal is authorized <strong>only</strong> from the set returned by
 * {@link #grantedPermissions()}: if the required permission is not present (either explicitly or
 * through the {@code "*"} wildcard used by the flat permission store), access is denied and the
 * caller must not fall back to role resolution. Implementations must never return {@code null}
 * and must return an immutable snapshot so callers cannot mutate the principal's grants.
 */
@FunctionalInterface
public interface PermissionBearingPrincipal {

    /**
     * Permission names granted directly to this principal.
     *
     * @return the granted permission names, never {@code null} (an empty set means "no permissions")
     */
    Set<String> grantedPermissions();
}

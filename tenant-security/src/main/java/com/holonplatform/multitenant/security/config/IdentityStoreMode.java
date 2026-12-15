package com.holonplatform.multitenant.security.config;

/**
 * Storage mode for an identity-platform store.
 *
 * <ul>
 *   <li>{@link #AUTO} — datastore-backed when a Holon {@code Datastore} bean is available, else
 *       an in-memory fallback (logged as a warning).</li>
 *   <li>{@link #MEMORY} — always in-memory, even when a Datastore exists (development/tests).</li>
 *   <li>{@link #DATASTORE} — require a Datastore; startup fails if none is configured (fail
 *       closed rather than silently persisting nothing).</li>
 * </ul>
 */
public enum IdentityStoreMode {
    AUTO,
    MEMORY,
    DATASTORE
}

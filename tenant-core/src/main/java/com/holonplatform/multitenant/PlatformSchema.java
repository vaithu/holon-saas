package com.holonplatform.multitenant;

/**
 * The schema the framework's <em>operator</em> data lives in: the audit trail, the billing ledger
 * and the quota counters of every tenant, held once instead of once per tenant schema.
 *
 * <h2>Why a marker and not the real schema name</h2>
 * <p>The operator entities declare {@code @Table(schema = PlatformSchema.MARKER)}. JPA table
 * names are compile-time constants, but the schema the operator data actually lives in is a
 * deployment decision ({@code holon.tenant.data.platform-schema}). The framework therefore
 * installs a physical naming strategy that rewrites this marker into the configured schema name,
 * quoted for the dialect in use, and strips it entirely when the deployment has no platform
 * schema of its own — in which case the operator tables resolve in whatever schema the connection
 * points at, which is what a shared-schema deployment wants.
 *
 * <p>That is also why the marker is the literal name {@code platform}: a deployment that keeps the
 * documented default keeps working even when no naming strategy is installed, and a deployment
 * that does not have a schema called {@code platform} gets a "schema not found" error naming the
 * missing schema rather than a silently misrouted table.
 */
public final class PlatformSchema {

	private PlatformSchema() {
	}

	/**
	 * The schema name the operator entities declare, and the default name of the platform schema.
	 */
	public static final String MARKER = "platform";

	/**
	 * Whether the given schema name is the operator-schema marker.
	 *
	 * @param schemaName the schema name as it appears in a JPA mapping or Hibernate setting; may be
	 *        null
	 * @return {@code true} when it names the marker, ignoring case
	 */
	public static boolean isMarker(String schemaName) {
		return schemaName != null && MARKER.equalsIgnoreCase(schemaName.trim());
	}
}
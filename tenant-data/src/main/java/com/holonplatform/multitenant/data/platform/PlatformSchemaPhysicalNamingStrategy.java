package com.holonplatform.multitenant.data.platform;

import java.io.Serial;
import java.util.Objects;

import org.hibernate.boot.model.naming.Identifier;
import org.hibernate.boot.model.naming.PhysicalNamingStrategy;
import org.hibernate.engine.jdbc.env.spi.JdbcEnvironment;

import com.holonplatform.multitenant.PlatformSchema;

/**
 * Physical naming strategy that routes the framework's operator tables — audit, billing and quota
 * — into the platform schema, and leaves every other identifier exactly as the application's own
 * naming strategy would have produced it.
 *
 * <h2>How it routes</h2>
 * <p>The operator entities declare {@code @Table(schema = PlatformSchema.MARKER)}. This strategy
 * rewrites that marker into the configured platform schema name, quoted, because the schema is
 * created by Flyway with its exact case and an unquoted reference would fold to a different one on
 * H2. Hibernate then builds the qualified name itself, which is what makes JPA queries, Spring
 * Data repositories and Holon's JPQL bulk statements all address the same table.
 *
 * <p>When no platform schema is configured the marker is stripped instead, so the operator tables
 * resolve in whatever schema the connection points at — the shared schema of a {@code SHARED}
 * deployment, or the tenant's own database under {@code DATABASE_PER_TENANT}.
 *
 * <h2>Why it delegates</h2>
 * <p>An application may install a naming strategy of its own (a {@code PhysicalNamingStrategy}
 * bean, or {@code spring.jpa.hibernate.naming.physical-strategy}). Replacing it would silently
 * change how that application's own tables and columns are named, so every other identifier is
 * passed to the delegate and only the operator marker is rewritten.
 */
public final class PlatformSchemaPhysicalNamingStrategy implements PhysicalNamingStrategy {

	@Serial
	private static final long serialVersionUID = 1L;

	private final PhysicalNamingStrategy delegate;

	/** The platform schema name, or {@code null} to resolve operator tables unqualified. */
	private final String platformSchema;

	/**
	 * @param delegate       the naming strategy that would otherwise be in effect; must not be null
	 * @param platformSchema the schema the operator tables live in, or {@code null} when the
	 *                       deployment has none and they must resolve unqualified
	 */
	public PlatformSchemaPhysicalNamingStrategy(PhysicalNamingStrategy delegate, String platformSchema) {
		this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
		this.platformSchema = platformSchema;
	}

	@Override
	public Identifier toPhysicalCatalogName(Identifier name, JdbcEnvironment context) {
		return delegate.toPhysicalCatalogName(name, context);
	}

	@Override
	public Identifier toPhysicalSchemaName(Identifier name, JdbcEnvironment context) {
		Identifier physical = delegate.toPhysicalSchemaName(name, context);
		if (physical == null || !PlatformSchema.isMarker(physical.getText())) {
			return physical;
		}
		if (platformSchema == null || platformSchema.isBlank()) {
			// No platform schema: strip the marker so the table resolves in the connection's own
			// schema. Returning null is what an unmapped schema identifier would have produced.
			return null;
		}
		// Quoted on purpose: the platform schema is created with its exact case, and an unquoted
		// reference folds to a different one on H2 (PUBLIC) and on some PostgreSQL configurations.
		return Identifier.toIdentifier(platformSchema, true);
	}

	@Override
	public Identifier toPhysicalTableName(Identifier name, JdbcEnvironment context) {
		return delegate.toPhysicalTableName(name, context);
	}

	@Override
	public Identifier toPhysicalSequenceName(Identifier name, JdbcEnvironment context) {
		return delegate.toPhysicalSequenceName(name, context);
	}

	@Override
	public Identifier toPhysicalColumnName(Identifier name, JdbcEnvironment context) {
		return delegate.toPhysicalColumnName(name, context);
	}

	@Override
	public Identifier toPhysicalTypeName(Identifier name, JdbcEnvironment context) {
		return delegate.toPhysicalTypeName(name, context);
	}
}
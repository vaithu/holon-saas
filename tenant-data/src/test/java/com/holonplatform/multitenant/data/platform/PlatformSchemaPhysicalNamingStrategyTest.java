package com.holonplatform.multitenant.data.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;

import org.hibernate.SessionFactory;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.model.naming.Identifier;
import org.hibernate.boot.model.naming.PhysicalNamingStrategy;
import org.hibernate.boot.model.naming.PhysicalNamingStrategyStandardImpl;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.junit.jupiter.api.Test;

import com.holonplatform.multitenant.PlatformSchema;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Proves the routing the operator tables depend on: an entity that declares the platform-schema
 * marker is written to the configured platform schema, and to the connection's own schema when
 * there is none — for inserts, JPQL queries and JPQL bulk updates alike, because they all go
 * through the same Hibernate mapping.
 */
class PlatformSchemaPhysicalNamingStrategyTest {


	@Entity(name = "probe")
	@Table(name = "tenant_probe", schema = PlatformSchema.MARKER)
	public static class ProbeEntity {

		@Id
		@Column(name = "id", nullable = false, length = 100)
		private String id;

		@Column(name = "tenant_id", nullable = false, length = 100)
		private String tenantId;

		@Column(name = "probe_value", length = 100)
		private String probeValue;

		public ProbeEntity() {
		}

		public ProbeEntity(String id, String tenantId, String probeValue) {
			this.id = id;
			this.tenantId = tenantId;
			this.probeValue = probeValue;
		}

		public String getId() { return id; }
		public void setId(String id) { this.id = id; }
		public String getTenantId() { return tenantId; }
		public void setTenantId(String tenantId) { this.tenantId = tenantId; }
		public String getProbeValue() { return probeValue; }
		public void setProbeValue(String probeValue) { this.probeValue = probeValue; }
	}

	@Test
	void markerIsRewrittenToTheConfiguredPlatformSchema() throws Exception {
		String url = url();
		createSchemas(url);

		try (SessionFactory sessionFactory = sessionFactory(url, new PlatformSchemaPhysicalNamingStrategy(
				new PhysicalNamingStrategyStandardImpl(), "platform"))) {

			sessionFactory.inTransaction(session -> session.persist(new ProbeEntity("p1", "acme", "before")));

			sessionFactory.inTransaction(session -> {
				ProbeEntity loaded = session.createQuery("select p from probe p where p.id = :id", ProbeEntity.class)
						.setParameter("id", "p1").getSingleResult();
				assertNotNull(loaded);
				assertEquals("acme", loaded.getTenantId());
			});

			sessionFactory.inTransaction(session -> session
					.createQuery("update probe p set p.probeValue = :v where p.id = :id")
					.setParameter("v", "after").setParameter("id", "p1").executeUpdate());

			assertEquals("after", value(url, "SELECT probe_value FROM \"platform\".tenant_probe WHERE id = 'p1'"));
			assertEquals(0, count(url, "SELECT COUNT(*) FROM PUBLIC.tenant_probe"));
		}
	}

	@Test
	void markerIsStrippedWhenThereIsNoPlatformSchema() throws Exception {
		String url = url();
		createSchemas(url);

		try (SessionFactory sessionFactory = sessionFactory(url, new PlatformSchemaPhysicalNamingStrategy(
				new PhysicalNamingStrategyStandardImpl(), null))) {

			sessionFactory.inTransaction(session -> session.persist(new ProbeEntity("p2", "acme", "unqualified")));

			assertEquals("unqualified", value(url, "SELECT probe_value FROM PUBLIC.tenant_probe WHERE id = 'p2'"));
			assertEquals(0, count(url, "SELECT COUNT(*) FROM \"platform\".tenant_probe"));
		}
	}

	@Test
	void otherSchemasAreLeftToTheDelegate() {
		PhysicalNamingStrategy delegate = new PhysicalNamingStrategyStandardImpl();
		PlatformSchemaPhysicalNamingStrategy strategy = new PlatformSchemaPhysicalNamingStrategy(delegate, "ops");

		Identifier application = Identifier.toIdentifier("crm_schema");
		assertSame(application, strategy.toPhysicalSchemaName(application, null));
		assertNull(strategy.toPhysicalSchemaName(null, null));
	}

	@Test
	void customizerWrapsTheStrategyTheApplicationConfigured() {
		PhysicalNamingStrategy applicationStrategy = new PhysicalNamingStrategyStandardImpl();
		Map<String, Object> properties = new HashMap<>();
		properties.put(PlatformSchemaNamingStrategyCustomizer.PHYSICAL_NAMING_STRATEGY, applicationStrategy);

		new PlatformSchemaNamingStrategyCustomizer("ops").customize(properties);

		Object installed = properties.get(PlatformSchemaNamingStrategyCustomizer.PHYSICAL_NAMING_STRATEGY);
		PlatformSchemaPhysicalNamingStrategy wrapper =
				assertInstanceOf(PlatformSchemaPhysicalNamingStrategy.class, installed);
		// A non-marker schema must reach the application's own strategy unchanged.
		Identifier application = Identifier.toIdentifier("crm_schema");
		assertSame(application, wrapper.toPhysicalSchemaName(application, null));
	}

	@Test
	void customizerFallsBackToHibernateDefaultWhenNothingIsConfigured() {
		Map<String, Object> properties = new HashMap<>();

		new PlatformSchemaNamingStrategyCustomizer(null).customize(properties);

		assertInstanceOf(PlatformSchemaPhysicalNamingStrategy.class,
				properties.get(PlatformSchemaNamingStrategyCustomizer.PHYSICAL_NAMING_STRATEGY));
	}

	// -------------------------------------------------------------------------
	// Fixtures
	// -------------------------------------------------------------------------

	/** A database of its own per test: the two routing tests assert on row counts in both schemas. */
	private static String url() {
		return "jdbc:h2:mem:platformnaming-" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
	}

	private static void createSchemas(String url) throws Exception {
		try (Connection connection = DriverManager.getConnection(url, "sa", "");
				Statement statement = connection.createStatement()) {
			// The schema is created with its exact case, as Flyway creates it; the table name is
			// unquoted inside it, as the platform scripts create it.
			statement.execute("CREATE SCHEMA IF NOT EXISTS \"platform\"");
			statement.execute("CREATE TABLE IF NOT EXISTS \"platform\".tenant_probe ("
					+ "id VARCHAR(100) NOT NULL PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL, probe_value VARCHAR(100))");
			// A same-named table in the default schema: if routing is wrong, rows land here.
			statement.execute("CREATE TABLE IF NOT EXISTS tenant_probe ("
					+ "id VARCHAR(100) NOT NULL PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL, probe_value VARCHAR(100))");
		}
	}

	private static SessionFactory sessionFactory(String url, PhysicalNamingStrategy strategy) {
		StandardServiceRegistry registry = new StandardServiceRegistryBuilder()
				.applySetting("hibernate.connection.url", url)
				.applySetting("hibernate.connection.driver_class", "org.h2.Driver")
				.applySetting("hibernate.connection.username", "sa")
				.applySetting("hibernate.connection.password", "")
				.applySetting("hibernate.hbm2ddl.auto", "none")
				.applySetting("jakarta.persistence.validation.mode", "none")
				.build();
		return new MetadataSources(registry)
				.addAnnotatedClass(ProbeEntity.class)
				.getMetadataBuilder()
				.applyPhysicalNamingStrategy(strategy)
				.build()
				.buildSessionFactory();
	}

	private static String value(String url, String sql) throws Exception {
		try (Connection connection = DriverManager.getConnection(url, "sa", "");
				Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery(sql)) {
			return rs.next() ? rs.getString(1) : null;
		}
	}

	private static int count(String url, String sql) throws Exception {
		try (Connection connection = DriverManager.getConnection(url, "sa", "");
				Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery(sql)) {
			return rs.next() ? rs.getInt(1) : -1;
		}
	}
}
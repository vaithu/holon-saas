package com.holonplatform.multitenant.data.platform;

import java.util.Map;

import org.hibernate.boot.model.naming.PhysicalNamingStrategy;
import org.hibernate.boot.model.naming.PhysicalNamingStrategyStandardImpl;
import org.springframework.core.Ordered;

/**
 * Installs {@link PlatformSchemaPhysicalNamingStrategy} around whatever physical naming strategy
 * the application would otherwise use.
 *
 * <p>Registered as a {@code HibernatePropertiesCustomizer} rather than as a
 * {@code PhysicalNamingStrategy} bean, for two reasons: an application that defines its own
 * strategy bean must keep it (a second bean would make Spring's lookup ambiguous), and the
 * customizer runs after Spring Boot's own naming customizer, so the strategy already in the
 * property map — instance, class or class name — is the one that gets wrapped.
 */
public final class PlatformSchemaNamingStrategyCustomizer implements Ordered,
		org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer {

	/** The Hibernate setting that names the physical naming strategy. */
	static final String PHYSICAL_NAMING_STRATEGY = "hibernate.physical_naming_strategy";

	private final String platformSchema;

	/**
	 * @param platformSchema the schema the operator tables live in, or {@code null} when the
	 *                       deployment has none and they must resolve unqualified
	 */
	public PlatformSchemaNamingStrategyCustomizer(String platformSchema) {
		this.platformSchema = platformSchema;
	}

	@Override
	public int getOrder() {
		// After every other customizer, so the strategy in the map is the final one.
		return Ordered.LOWEST_PRECEDENCE;
	}

	@Override
	public void customize(Map<String, Object> hibernateProperties) {
		PhysicalNamingStrategy delegate = resolve(hibernateProperties.get(PHYSICAL_NAMING_STRATEGY));
		hibernateProperties.put(PHYSICAL_NAMING_STRATEGY,
				new PlatformSchemaPhysicalNamingStrategy(delegate, platformSchema));
	}

	/**
	 * Turns whatever Hibernate would have resolved into a strategy instance: the setting accepts an
	 * instance, a {@link Class} or a class name, and is absent when the application did not choose
	 * one — in which case Hibernate's own default applies.
	 */
	private static PhysicalNamingStrategy resolve(Object configured) {
		if (configured == null) {
			return new PhysicalNamingStrategyStandardImpl();
		}
		if (configured instanceof PhysicalNamingStrategy strategy) {
			return strategy;
		}
		if (configured instanceof Class<?> type) {
			return instantiate(type.getName(), type);
		}
		if (configured instanceof String className) {
			String name = className.trim();
			if (name.isEmpty()) {
				return new PhysicalNamingStrategyStandardImpl();
			}
			try {
				return instantiate(name, Class.forName(name, true, classLoader()));
			} catch (ClassNotFoundException e) {
				throw new IllegalStateException("The configured physical naming strategy '" + name
						+ "' was not found on the classpath, so the framework cannot route the operator "
						+ "tables (audit, billing, quota) around it.", e);
			}
		}
		throw new IllegalStateException("The configured physical naming strategy is of type '"
				+ configured.getClass().getName() + "', which is neither a PhysicalNamingStrategy, a "
				+ "Class nor a class name, so the framework cannot route the operator tables (audit, "
				+ "billing, quota) around it.");
	}

	private static PhysicalNamingStrategy instantiate(String name, Class<?> type) {
		if (!PhysicalNamingStrategy.class.isAssignableFrom(type)) {
			throw new IllegalStateException("The configured physical naming strategy '" + name
					+ "' does not implement PhysicalNamingStrategy, so the framework cannot route the "
					+ "operator tables (audit, billing, quota) around it.");
		}
		try {
			return (PhysicalNamingStrategy) type.getDeclaredConstructor().newInstance();
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("The configured physical naming strategy '" + name
					+ "' could not be instantiated (a public no-argument constructor is required), so "
					+ "the framework cannot route the operator tables (audit, billing, quota) around it.",
					e);
		}
	}

	private static ClassLoader classLoader() {
		ClassLoader loader = Thread.currentThread().getContextClassLoader();
		return loader != null ? loader : PlatformSchemaNamingStrategyCustomizer.class.getClassLoader();
	}
}
package com.holonplatform.multitenant.lifecycle;

import java.util.List;

/**
 * SPI contributing the tables whose rows belong to a tenant.
 *
 * <p>The framework's own contribution is {@link FrameworkTenantTables#registry()}; an application
 * that keeps tenant data in tables of its own can contribute descriptors too, so a single
 * data-access implementation can export and erase them alongside the framework's.
 *
 * <p>Declaring a table here is a claim that its rows are tenant data. Tables that merely exist in
 * the tenant schema — cluster-wide lock tables, plan-level defaults — must not be declared:
 * erasing or exporting them would damage state that belongs to no single tenant.
 */
@FunctionalInterface
public interface TenantTableRegistry {

	/**
	 * The tables contributed by this registry.
	 *
	 * @return the descriptors; never null (an empty list contributes nothing)
	 */
	List<TenantTableDescriptor> tables();
}

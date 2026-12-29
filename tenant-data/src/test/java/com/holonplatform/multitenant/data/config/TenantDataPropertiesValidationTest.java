package com.holonplatform.multitenant.data.config;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The configuration rules {@link TenantDataProperties} enforces at startup, including the two
 * values that are deliberately left alone: a pool size of zero or less (which disables the
 * connection budget for a provider that sizes its own pools) and a zero pool timeout (which
 * HikariCP reads as "no limit").
 */
class TenantDataPropertiesValidationTest {

	@Test
	void theShippedDefaultsAreValid() {
		assertThatCode(() -> new TenantDataProperties().validate()).doesNotThrowAnyException();
	}

	@Test
	void aMissingStrategyOrDialectIsRejected() {
		TenantDataProperties noStrategy = new TenantDataProperties();
		noStrategy.setSchemaStrategy(null);
		assertThatThrownBy(noStrategy::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.data.schema-strategy");

		TenantDataProperties noDialect = new TenantDataProperties();
		noDialect.setDialect(null);
		assertThatThrownBy(noDialect::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.data.dialect");
	}

	@Test
	void aPoolCountBelowOneIsRejected() {
		TenantDataProperties properties = new TenantDataProperties();
		properties.setMaxPools(0);

		assertThatThrownBy(properties::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.data.max-pools");
	}

	@Test
	void negativePoolTimeoutsAreRejected_butZeroIsAccepted() {
		TenantDataProperties negative = new TenantDataProperties();
		negative.setPoolIdleTimeoutMs(-1L);
		assertThatThrownBy(negative::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.data.pool-idle-timeout-ms");

		TenantDataProperties zero = new TenantDataProperties();
		zero.setPoolIdleTimeoutMs(0L);
		zero.setPoolMaxLifetimeMs(0L);
		assertThatCode(zero::validate).doesNotThrowAnyException();
	}

	@Test
	void aPoolSizeOfZeroOrLessIsAcceptedHere() {
		// The registry reads it as "no connection budget"; only the default provider's own bean
		// method rejects it, because only that provider hands the value to HikariCP.
		TenantDataProperties properties = new TenantDataProperties();
		properties.setPoolMaxSize(0);

		assertThatCode(properties::validate).doesNotThrowAnyException();
	}

	@Test
	void migrationLocationsMustNameAtLeastOneUsableLocation() {
		TenantDataProperties empty = new TenantDataProperties();
		empty.setMigrationLocations(new String[0]);
		assertThatThrownBy(empty::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.data.migration-locations");

		TenantDataProperties blank = new TenantDataProperties();
		blank.setMigrationLocations(new String[] { "classpath:db/tenant-migration", " " });
		assertThatThrownBy(blank::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("must not contain a null or blank entry");
	}

	@Test
	void thePlatformHistoryTableAndBaselineVersionMustBeNamed() {
		TenantDataProperties noHistoryTable = new TenantDataProperties();
		noHistoryTable.getPlatformMigration().setHistoryTable(" ");
		assertThatThrownBy(noHistoryTable::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.data.platform-migration.history-table");

		TenantDataProperties noBaseline = new TenantDataProperties();
		noBaseline.getPlatformMigration().setBaselineVersion("");
		assertThatThrownBy(noBaseline::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.data.platform-migration.baseline-version");
	}
	@Test
	void thePlatformSchemaMustBeASafeIdentifierWhenItIsSet() {
		// The name ends up inside DDL and connection-init SQL, where it cannot be parameterised.
		TenantDataProperties unsafe = new TenantDataProperties();
		unsafe.setPlatformSchema("platform; DROP SCHEMA tenant_acme");
		assertThatThrownBy(unsafe::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.data.platform-schema");

		TenantDataProperties blank = new TenantDataProperties();
		blank.setPlatformSchema("  ");
		assertThatThrownBy(blank::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.data.platform-schema");

		TenantDataProperties named = new TenantDataProperties();
		named.setPlatformSchema("platform");
		assertThatCode(named::validate).doesNotThrowAnyException();
	}
}
package com.holonplatform.multitenant.data.config;

import com.holonplatform.multitenant.data.TenantSchemaStrategy;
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
	void theSharedHistoryTableAndBaselineVersionMustBeNamed_underShared() {
		TenantDataProperties noHistoryTable = shared();
		noHistoryTable.getSharedMigration().setHistoryTable(" ");
		assertThatThrownBy(noHistoryTable::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.data.shared-migration.history-table");

		TenantDataProperties noBaseline = shared();
		noBaseline.getSharedMigration().setBaselineVersion("");
		assertThatThrownBy(noBaseline::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.data.shared-migration.baseline-version");
	}

	@Test
	void theSharedHistoryTableMustNotBeSharedWithAnotherRun() {
		// Under SHARED the platform run and the shared run target the same schema, and both shipped
		// script sets start at V1: one history table holding both makes Flyway refuse to start.
		TenantDataProperties sameAsPlatform = shared();
		sameAsPlatform.getSharedMigration()
				.setHistoryTable(sameAsPlatform.getPlatformMigration().getHistoryTable());
		assertThatThrownBy(sameAsPlatform::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("must differ from holon.tenant.data.platform-migration.history-table");

		TenantDataProperties flywayDefault = shared();
		flywayDefault.getSharedMigration().setHistoryTable("FLYWAY_SCHEMA_HISTORY");
		assertThatThrownBy(flywayDefault::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("must not be Flyway's own default table");
	}

	@Test
	void theSharedNamesAreNotCheckedWhereTheSharedRunNeverHappens() {
		// Under any other strategy the shared run is not registered, and a switched-off run reads
		// nothing: a deployment is never failed over a value it does not use.
		TenantDataProperties perTenant = new TenantDataProperties();
		perTenant.getSharedMigration().setHistoryTable(" ");
		assertThatCode(perTenant::validate).doesNotThrowAnyException();

		TenantDataProperties switchedOff = shared();
		switchedOff.getSharedMigration().setEnabled(false);
		switchedOff.getSharedMigration().setHistoryTable(" ");
		assertThatCode(switchedOff::validate).doesNotThrowAnyException();
	}

	/** Properties as a SHARED deployment binds them, with the shared run on (the default). */
	private static TenantDataProperties shared() {
		TenantDataProperties properties = new TenantDataProperties();
		properties.setSchemaStrategy(TenantSchemaStrategy.SHARED);
		return properties;
	}
}
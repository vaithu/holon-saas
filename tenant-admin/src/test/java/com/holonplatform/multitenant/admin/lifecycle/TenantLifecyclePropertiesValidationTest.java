package com.holonplatform.multitenant.admin.lifecycle;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The configuration rules {@link TenantLifecycleProperties} enforces at startup: an export
 * directory that cannot hold the tenant's only copy of its data, and a reaper schedule that only
 * matters while the reaper runs.
 */
class TenantLifecyclePropertiesValidationTest {

	@Test
	void theShippedDefaultsAreValid() {
		assertThatCode(() -> new TenantLifecycleProperties().validate()).doesNotThrowAnyException();
	}

	@Test
	void aBlankExportDirectoryIsRejected() {
		TenantLifecycleProperties properties = new TenantLifecycleProperties();
		properties.setExportDirectory("   ");

		assertThatThrownBy(properties::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.lifecycle.export-directory");
	}

	@Test
	void anEnabledReaperNeedsAUsableSchedule() {
		TenantLifecycleProperties noInterval = new TenantLifecycleProperties();
		noInterval.getReaper().setFixedDelayMs(0L);
		assertThatThrownBy(noInterval::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.lifecycle.reaper.fixed-delay-ms");

		TenantLifecycleProperties noLease = new TenantLifecycleProperties();
		noLease.getReaper().setLease(Duration.ZERO);
		assertThatThrownBy(noLease::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.lifecycle.reaper.lease");
	}

	@Test
	void aDisabledReaperIsNotChecked() {
		// A deployment that switched the reconciler off must not fail an upgrade because of a
		// leftover interval in its configuration.
		TenantLifecycleProperties properties = new TenantLifecycleProperties();
		properties.getReaper().setEnabled(false);
		properties.getReaper().setFixedDelayMs(0L);
		properties.getReaper().setLease(Duration.ZERO);

		assertThatCode(properties::validate).doesNotThrowAnyException();
	}
}
package com.holonplatform.multitenant.admin.lifecycle;

import com.holonplatform.multitenant.config.ConfigurationChecks;
import com.holonplatform.multitenant.lifecycle.DataDisposition;
import com.holonplatform.multitenant.lifecycle.ExportFormat;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Objects;

/**
 * Configuration for the tenant lifecycle/offboarding workflow.
 *
 * <p>Prefix: {@code holon.tenant.lifecycle}.
 *
 * <h2>Fail-closed defaults and opt-outs</h2>
 * <ul>
 *   <li>{@link #isExportRequired()} defaults to {@code true}: termination refuses to proceed
 *       unless an exporter for the requested format reports
 *       {@link com.holonplatform.multitenant.admin.lifecycle.export.TenantDataExporter#exportsTenantData()}.
 *       A registered exporter that would write only the platform tenant registry row — the
 *       built-in JSONL/CSV exporters without a {@code TenantDataExportSource} bean — does not
 *       count, because no copy of the tenant's own data would exist. Set
 *       {@code holon.tenant.lifecycle.export-required=false} to opt out and allow data to be
 *       purged without an export — documented as unsafe, because the data is lost irreversibly.</li>
 *   <li>{@link #isAnonymiseRequired()} defaults to {@code true}: the
 *       {@link DataDisposition#ANONYMISE} disposition refuses to advance if no
 *       {@code TenantDataAnonymizer} bean is registered, so a tenant is never recorded as
 *       anonymised while nothing was anonymised. Set
 *       {@code holon.tenant.lifecycle.anonymise-required=false} to opt out — documented as
 *       unsafe, because tenant data is then recorded as anonymised without being touched.</li>
 *   <li>{@link #isPurgeRequired()} defaults to {@code true}: the {@link DataDisposition#DELETE}
 *       disposition refuses to advance if no erasure participant exists — that is, neither a
 *       {@code TenantDataPurger} bean nor a {@code TenantSchemaCleanup} bean that reports
 *       {@code canDropSchema()} (dropping the tenant schema erases the tenant's data; a cleanup
 *       that can only evict the pool does not). Set
 *       {@code holon.tenant.lifecycle.purge-required=false} to opt out — documented as unsafe,
 *       because tenant data is then recorded as purged without being erased.</li>
 *   <li>{@link #getDefaultDisposition()} defaults to {@link DataDisposition#DELETE} (erasure).
 *       Choose {@link DataDisposition#ANONYMISE} to keep tenant schema structure while scrubbing
 *       identifying data.</li>
 * </ul>
 */
@ConfigurationProperties(prefix = "holon.tenant.lifecycle")
public class TenantLifecycleProperties implements InitializingBean {

	/** Default retention window between TERMINATED and data disposition. Default: 30 days. */
	private Duration defaultRetention = Duration.ofDays(30);

	/** Default disposition when the termination request does not specify one. Default: DELETE. */
	private DataDisposition defaultDisposition = DataDisposition.DELETE;

	/** Default export format when the termination request does not specify one. Default: JSONL. */
	private ExportFormat defaultExportFormat = ExportFormat.JSONL;

	/**
	 * Directory into which tenant data exports are written; each tenant gets a subdirectory
	 * named after its id. Default: {@code <java.io.tmpdir>/holon-tenant-exports}.
	 *
	 * <p>In production this should point at durable storage: the export is the tenant's only
	 * copy of data retained after erasure.
	 */
	private String exportDirectory = System.getProperty("java.io.tmpdir") + "/holon-tenant-exports";

	/**
	 * Whether the data-export step is mandatory before termination. Default: {@code true}.
	 * Setting this to {@code false} is an explicit opt-out from fail-closed behaviour: a
	 * termination with no matching exporter — or with only exporters that report
	 * {@code exportsTenantData() == false}, i.e. that would write nothing but the platform tenant
	 * registry row — will proceed without an export.
	 */
	private boolean exportRequired = true;

	/**
	 * Whether the ANONYMISE disposition requires at least one {@code TenantDataAnonymizer}
	 * participant. Default: {@code true}. Setting this to {@code false} is an explicit,
	 * <strong>unsafe</strong> opt-out: the tenant is recorded as anonymised even though no data
	 * was anonymised.
	 */
	private boolean anonymiseRequired = true;

	/**
	 * Whether the DELETE disposition requires at least one erasure participant — a
	 * {@code TenantDataPurger}, or a {@code TenantSchemaCleanup} bean that reports
	 * {@code canDropSchema()}. Default: {@code true}. Setting this to {@code false} is an
	 * explicit, <strong>unsafe</strong> opt-out: the tenant is recorded as purged even though no
	 * data was erased.
	 */
	private boolean purgeRequired = true;

	/** Scheduled reconciler settings ({@code holon.tenant.lifecycle.reaper.*}). */
	private Reaper reaper = new Reaper();

	public Duration getDefaultRetention() {
		return defaultRetention;
	}

	public void setDefaultRetention(Duration defaultRetention) {
		this.defaultRetention = Objects.requireNonNull(defaultRetention, "defaultRetention must not be null");
		if (defaultRetention.isNegative()) {
			throw new IllegalArgumentException("defaultRetention must not be negative");
		}
		this.defaultRetention = defaultRetention;
	}

	public DataDisposition getDefaultDisposition() {
		return defaultDisposition;
	}

	public void setDefaultDisposition(DataDisposition defaultDisposition) {
		this.defaultDisposition = Objects.requireNonNull(defaultDisposition, "defaultDisposition must not be null");
	}

	public ExportFormat getDefaultExportFormat() {
		return defaultExportFormat;
	}

	public void setDefaultExportFormat(ExportFormat defaultExportFormat) {
		this.defaultExportFormat = Objects.requireNonNull(defaultExportFormat, "defaultExportFormat must not be null");
	}

	public String getExportDirectory() {
		return exportDirectory;
	}

	public void setExportDirectory(String exportDirectory) {
		this.exportDirectory = Objects.requireNonNull(exportDirectory, "exportDirectory must not be null");
	}

	public boolean isExportRequired() {
		return exportRequired;
	}

	public void setExportRequired(boolean exportRequired) {
		this.exportRequired = exportRequired;
	}

	public boolean isAnonymiseRequired() {
		return anonymiseRequired;
	}

	public void setAnonymiseRequired(boolean anonymiseRequired) {
		this.anonymiseRequired = anonymiseRequired;
	}

	public boolean isPurgeRequired() {
		return purgeRequired;
	}

	public void setPurgeRequired(boolean purgeRequired) {
		this.purgeRequired = purgeRequired;
	}

	public Reaper getReaper() {
		return reaper;
	}

	public void setReaper(Reaper reaper) {
		this.reaper = Objects.requireNonNull(reaper, "reaper must not be null");
	}

	/**
	 * Fails startup when a bound value cannot work.
	 *
	 * <p>A blank export directory makes every export fail at the moment a tenant is terminated —
	 * the one moment the data cannot be recovered from anywhere else. The reaper's schedule is only
	 * checked when the reaper is enabled: a deployment that switched it off must not fail an upgrade
	 * because of a leftover interval in its configuration.
	 */
	public void validate() {
		ConfigurationChecks.requireNotNull(defaultDisposition, "holon.tenant.lifecycle.default-disposition");
		ConfigurationChecks.requireNotNull(defaultExportFormat, "holon.tenant.lifecycle.default-export-format");
		ConfigurationChecks.requireNotBlank(exportDirectory, "holon.tenant.lifecycle.export-directory");
		ConfigurationChecks.requireNotNull(reaper, "holon.tenant.lifecycle.reaper");
		if (reaper.isEnabled()) {
			ConfigurationChecks.requirePositive(reaper.getFixedDelayMs(),
					"holon.tenant.lifecycle.reaper.fixed-delay-ms");
			ConfigurationChecks.requirePositive(reaper.getLease(), "holon.tenant.lifecycle.reaper.lease");
		}
	}

	@Override
	public void afterPropertiesSet() {
		validate();
	}

	/**
	 * Scheduled offboarding reconciler configuration.
	 */
	public static class Reaper {

		/** Whether the offboarding reconciler bean is registered. Default: {@code true}. */
		private boolean enabled = true;

		/** Fixed delay between reconciliation runs, in milliseconds. Default: 5 minutes. */
		private long fixedDelayMs = 300_000L;

		/** Job-lock lease; must exceed worst-case reconciliation runtime. Default: 10 minutes. */
		private Duration lease = Duration.ofMinutes(10);

		public boolean isEnabled() {
			return enabled;
		}

		public void setEnabled(boolean enabled) {
			this.enabled = enabled;
		}

		public long getFixedDelayMs() {
			return fixedDelayMs;
		}

		public void setFixedDelayMs(long fixedDelayMs) {
			this.fixedDelayMs = fixedDelayMs;
		}

		public Duration getLease() {
			return lease;
		}

		public void setLease(Duration lease) {
			this.lease = Objects.requireNonNull(lease, "lease must not be null");
		}
	}
}

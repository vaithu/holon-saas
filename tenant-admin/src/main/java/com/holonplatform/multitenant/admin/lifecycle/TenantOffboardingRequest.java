package com.holonplatform.multitenant.admin.lifecycle;

import com.holonplatform.multitenant.lifecycle.DataDisposition;
import com.holonplatform.multitenant.lifecycle.ExportFormat;

import java.time.Duration;
import java.util.Objects;

/**
 * Parameters for a tenant termination request.
 *
 * <p>Any field left {@code null} falls back to the configured default
 * ({@code holon.tenant.lifecycle.*}, see {@link TenantLifecycleProperties}). The values are
 * recorded on the lifecycle snapshot at the moment termination begins, so a resumed termination
 * after a crash uses the same retention window and disposition that were originally agreed.
 */
public final class TenantOffboardingRequest {

	private final String tenantId;
	private final String reason;
	private final DataDisposition disposition;
	private final Duration retention;
	private final ExportFormat exportFormat;

	private TenantOffboardingRequest(Builder builder) {
		this.tenantId = builder.tenantId;
		this.reason = builder.reason;
		this.disposition = builder.disposition;
		this.retention = builder.retention;
		this.exportFormat = builder.exportFormat;
	}

	public String tenantId() {
		return tenantId;
	}

	public String reason() {
		return reason;
	}

	public DataDisposition disposition() {
		return disposition;
	}

	public Duration retention() {
		return retention;
	}

	public ExportFormat exportFormat() {
		return exportFormat;
	}

	public static Builder builder(String tenantId) {
		return new Builder(tenantId);
	}

	public static final class Builder {

		private final String tenantId;
		private String reason;
		private DataDisposition disposition;
		private Duration retention;
		private ExportFormat exportFormat;

		private Builder(String tenantId) {
			this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
		}

		public Builder reason(String reason) {
			this.reason = reason;
			return this;
		}

		public Builder disposition(DataDisposition disposition) {
			this.disposition = disposition;
			return this;
		}

		/** Retention window before data disposition; defaults to {@code holon.tenant.lifecycle.default-retention}. */
		public Builder retention(Duration retention) {
			if (retention != null && retention.isNegative()) {
				throw new IllegalArgumentException("retention must not be negative");
			}
			this.retention = retention;
			return this;
		}

		public Builder exportFormat(ExportFormat exportFormat) {
			this.exportFormat = exportFormat;
			return this;
		}

		public TenantOffboardingRequest build() {
			return new TenantOffboardingRequest(this);
		}
	}
}

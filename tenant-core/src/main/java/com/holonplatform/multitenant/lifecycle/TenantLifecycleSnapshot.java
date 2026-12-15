package com.holonplatform.multitenant.lifecycle;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Immutable snapshot of a tenant's persisted lifecycle/offboarding record.
 *
 * <p>The record is stored in the platform tenant registry (the existing
 * {@code tenant_attributes} table, under {@code _lifecycle.*} keys — see
 * {@link TenantLifecycleAttributes}) because the framework deliberately ships no platform-schema
 * migration: the application owns that schema and already creates the {@code tenant} tables.
 * Storing the state there keeps it durable, restart-safe and independent of the tenant schema,
 * which is dropped during offboarding.
 */
public record TenantLifecycleSnapshot(
		String tenantId,
		OffboardingState state,
		OffboardingStage stage,
		DataDisposition disposition,
		Duration retention,
		String reason,
		Instant requestedAt,
		Instant suspendedAt,
		Instant terminatedAt,
		Instant purgeAfter,
		ExportFormat exportFormat,
		String exportPath,
		boolean tombstoned,
		Instant tombstonedAt,
		String failure) {

	public TenantLifecycleSnapshot {
		Objects.requireNonNull(tenantId, "tenantId must not be null");
		Objects.requireNonNull(state, "state must not be null");
		if (stage == null) {
			stage = OffboardingStage.REQUESTED;
		}
		if (disposition == null) {
			disposition = DataDisposition.DELETE;
		}
		if (retention == null) {
			retention = Duration.ZERO;
		}
		if (exportFormat == null) {
			exportFormat = ExportFormat.JSONL;
		}
		if (retention.isNegative()) {
			throw new IllegalArgumentException("retention must not be negative");
		}
	}

	/** Returns a builder pre-populated with every field of this snapshot. */
	public Builder toBuilder() {
		return new Builder(tenantId, state)
				.stage(stage)
				.disposition(disposition)
				.retention(retention)
				.reason(reason)
				.requestedAt(requestedAt)
				.suspendedAt(suspendedAt)
				.terminatedAt(terminatedAt)
				.purgeAfter(purgeAfter)
				.exportFormat(exportFormat)
				.exportPath(exportPath)
				.tombstoned(tombstoned)
				.tombstonedAt(tombstonedAt)
				.failure(failure);
	}

	/**
	 * Starts a builder for a new lifecycle record for {@code tenantId} in {@code state}.
	 */
	public static Builder builder(String tenantId, OffboardingState state) {
		return new Builder(tenantId, state);
	}

	/**
	 * Fluent builder for {@link TenantLifecycleSnapshot}.
	 */
	public static final class Builder {

		private final String tenantId;
		private OffboardingState state;
		private OffboardingStage stage = OffboardingStage.REQUESTED;
		private DataDisposition disposition = DataDisposition.DELETE;
		private Duration retention = Duration.ZERO;
		private String reason;
		private Instant requestedAt;
		private Instant suspendedAt;
		private Instant terminatedAt;
		private Instant purgeAfter;
		private ExportFormat exportFormat = ExportFormat.JSONL;
		private String exportPath;
		private boolean tombstoned;
		private Instant tombstonedAt;
		private String failure;

		private Builder(String tenantId, OffboardingState state) {
			this.tenantId = Objects.requireNonNull(tenantId, "tenantId must not be null");
			this.state = Objects.requireNonNull(state, "state must not be null");
		}

		public Builder state(OffboardingState state) {
			this.state = Objects.requireNonNull(state, "state must not be null");
			return this;
		}

		public Builder stage(OffboardingStage stage) {
			this.stage = stage;
			return this;
		}

		public Builder disposition(DataDisposition disposition) {
			this.disposition = disposition;
			return this;
		}

		public Builder retention(Duration retention) {
			this.retention = retention;
			return this;
		}

		public Builder reason(String reason) {
			this.reason = reason;
			return this;
		}

		public Builder requestedAt(Instant requestedAt) {
			this.requestedAt = requestedAt;
			return this;
		}

		public Builder suspendedAt(Instant suspendedAt) {
			this.suspendedAt = suspendedAt;
			return this;
		}

		public Builder terminatedAt(Instant terminatedAt) {
			this.terminatedAt = terminatedAt;
			return this;
		}

		public Builder purgeAfter(Instant purgeAfter) {
			this.purgeAfter = purgeAfter;
			return this;
		}

		public Builder exportFormat(ExportFormat exportFormat) {
			this.exportFormat = exportFormat;
			return this;
		}

		public Builder exportPath(String exportPath) {
			this.exportPath = exportPath;
			return this;
		}

		public Builder tombstoned(boolean tombstoned) {
			this.tombstoned = tombstoned;
			return this;
		}

		public Builder tombstonedAt(Instant tombstonedAt) {
			this.tombstonedAt = tombstonedAt;
			return this;
		}

		public Builder failure(String failure) {
			this.failure = failure;
			return this;
		}

		public TenantLifecycleSnapshot build() {
			return new TenantLifecycleSnapshot(tenantId, state, stage, disposition, retention, reason,
					requestedAt, suspendedAt, terminatedAt, purgeAfter, exportFormat, exportPath,
					tombstoned, tombstonedAt, failure);
		}
	}
}

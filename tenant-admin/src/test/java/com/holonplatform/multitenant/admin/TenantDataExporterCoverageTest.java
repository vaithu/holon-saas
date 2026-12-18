package com.holonplatform.multitenant.admin;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.admin.lifecycle.export.CsvTenantDataExporter;
import com.holonplatform.multitenant.admin.lifecycle.export.ExportResult;
import com.holonplatform.multitenant.admin.lifecycle.export.JsonlTenantDataExporter;
import com.holonplatform.multitenant.admin.lifecycle.export.TenantDataExportContext;
import com.holonplatform.multitenant.admin.lifecycle.export.TenantDataExportSource;
import com.holonplatform.multitenant.admin.lifecycle.export.TenantDataExporter;
import com.holonplatform.multitenant.lifecycle.ExportFormat;
import com.holonplatform.multitenant.lifecycle.TenantTableDataAccess;
import com.holonplatform.multitenant.lifecycle.TenantTableDescriptor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The built-in exporters must declare whether they export tenant data at all: without a
 * {@link TenantDataExportSource} they write only the platform tenant registry row, and the
 * offboarding export step refuses to record such a run as an export.
 */
class TenantDataExporterCoverageTest {

	private static final TenantDataExportSource SOURCE = new TenantDataExportSource() {

		@Override
		public String datasetName() {
			return "rows";
		}

		@Override
		public List<Map<String, Object>> rows(TenantDataExportContext context) {
			return List.of();
		}
	};

	@Test
	@DisplayName("built-in exporters report no tenant data when no export source is registered")
	void builtInExportersWithoutSourcesExportNoTenantData() {
		assertThat(new JsonlTenantDataExporter(List.of()).exportsTenantData()).isFalse();
		assertThat(new CsvTenantDataExporter(List.of()).exportsTenantData()).isFalse();
		assertThat(new JsonlTenantDataExporter().exportsTenantData()).isFalse();
		assertThat(new CsvTenantDataExporter().exportsTenantData()).isFalse();
		assertThat(new JsonlTenantDataExporter(null).exportsTenantData()).isFalse();
		assertThat(new CsvTenantDataExporter(null).exportsTenantData()).isFalse();
	}

	@Test
	@DisplayName("built-in exporters report tenant data as soon as one source is registered")
	void builtInExportersWithASourceExportTenantData() {
		assertThat(new JsonlTenantDataExporter(List.of(SOURCE)).exportsTenantData()).isTrue();
		assertThat(new CsvTenantDataExporter(List.of(SOURCE)).exportsTenantData()).isTrue();
	}

	private static TenantTableDataAccess dataAccess(Exception readFailure) {
		return new TenantTableDataAccess() {
			@Override
			public List<TenantTableDescriptor> tables() {
				return List.of(TenantTableDescriptor.of("tenant_users", "tenant_id", "tenant-users"));
			}

			@Override
			public boolean canErase(String tenantId) {
				return true;
			}

			@Override
			public List<String> uncoveredTables(String tenantId) {
				return List.of();
			}

			@Override
			public int erase(String tenantId) {
				return 0;
			}

			@Override
			public Map<String, List<Map<String, Object>>> readDatasets(String tenantId) throws Exception {
				if (readFailure != null) {
					throw readFailure;
				}
				return Map.of("tenant_users", List.of(
						Map.of("tenant_id", tenantId, "email", "user@example.test")));
			}
		};
	}

	private static TenantDataExportContext context(Path directory) {
		return new TenantDataExportContext("acme",
				TenantDetails.builder("acme")
						.name("Acme Corporation")
						.plan(TenantPlan.FREE)
						.status(TenantStatus.SUSPENDED)
						.build(),
				directory, ExportFormat.JSONL, Instant.parse("2026-01-01T00:00:00Z"));
	}

	@Test
	@DisplayName("framework tenant tables count as tenant data even without export sources")
	void frameworkTablesCountAsTenantData() {
		TenantTableDataAccess access = dataAccess(null);

		assertThat(new JsonlTenantDataExporter(List.of(), access).exportsTenantData()).isTrue();
		assertThat(new CsvTenantDataExporter(List.of(), access).exportsTenantData()).isTrue();
		assertThat(new JsonlTenantDataExporter(List.of(), null).exportsTenantData()).isFalse();
	}

	@Test
	@DisplayName("built-in exporters write one dataset per framework table")
	void exportersWriteFrameworkDatasets(@TempDir Path tempDir) throws Exception {
		TenantTableDataAccess access = dataAccess(null);
		TenantDataExportContext jsonlContext = context(tempDir.resolve("jsonl"));
		JsonlTenantDataExporter jsonl = new JsonlTenantDataExporter(List.of(), access);

		ExportResult jsonlResult = jsonl.export(jsonlContext);

		// Two rows: the framework dataset plus the platform tenant registry row the built-in
		// exporters always write.
		assertThat(jsonlResult.rowCount()).isEqualTo(2);
		String content = Files.readString(jsonlResult.outputPath());
		assertThat(content).contains("\"dataset\":\"tenant_users\"");
		assertThat(content).contains("\"email\":\"user@example.test\"");

		TenantDataExportContext csvContext = new TenantDataExportContext("acme",
				jsonlContext.tenant(), tempDir.resolve("csv"), ExportFormat.CSV,
				jsonlContext.requestedAt());
		CsvTenantDataExporter csv = new CsvTenantDataExporter(List.of(), access);
		ExportResult csvResult = csv.export(csvContext);

		assertThat(csvResult.rowCount()).isEqualTo(2);
		Path tableFile = csvResult.outputPath().resolve("tenant_users.csv");
		assertThat(tableFile).exists();
		assertThat(Files.readString(tableFile)).contains("tenant_id").contains("email").contains("acme");
	}

	@Test
	@DisplayName("a failure reading framework datasets fails the export instead of omitting them")
	void frameworkReadFailureFailsExport(@TempDir Path tempDir) {
		TenantTableDataAccess failing = dataAccess(new java.sql.SQLException("read failed"));
		TenantDataExportContext jsonlContext = context(tempDir.resolve("jsonl"));
		JsonlTenantDataExporter jsonl = new JsonlTenantDataExporter(List.of(), failing);

		assertThatThrownBy(() -> jsonl.export(jsonlContext))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("acme")
				.hasCauseInstanceOf(java.sql.SQLException.class);

		TenantDataExportContext csvContext = new TenantDataExportContext("acme",
				jsonlContext.tenant(), tempDir.resolve("csv"), ExportFormat.CSV,
				jsonlContext.requestedAt());
		CsvTenantDataExporter csv = new CsvTenantDataExporter(List.of(), failing);

		assertThatThrownBy(() -> csv.export(csvContext))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("acme");
	}

	@Test
	@DisplayName("a custom exporter is assumed to export tenant data unless it says otherwise")
	void customExporterDefaultsToExportingTenantData() {
		TenantDataExporter custom = new TenantDataExporter() {

			@Override
			public ExportFormat format() {
				return ExportFormat.JSONL;
			}

			@Override
			public ExportResult export(TenantDataExportContext context) {
				return null;
			}
		};

		assertThat(custom.exportsTenantData()).isTrue();
	}
}

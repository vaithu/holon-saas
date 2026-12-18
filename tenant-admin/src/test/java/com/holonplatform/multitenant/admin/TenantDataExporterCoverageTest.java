package com.holonplatform.multitenant.admin;

import com.holonplatform.multitenant.admin.lifecycle.export.CsvTenantDataExporter;
import com.holonplatform.multitenant.admin.lifecycle.export.ExportResult;
import com.holonplatform.multitenant.admin.lifecycle.export.JsonlTenantDataExporter;
import com.holonplatform.multitenant.admin.lifecycle.export.TenantDataExportContext;
import com.holonplatform.multitenant.admin.lifecycle.export.TenantDataExportSource;
import com.holonplatform.multitenant.admin.lifecycle.export.TenantDataExporter;
import com.holonplatform.multitenant.lifecycle.ExportFormat;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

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

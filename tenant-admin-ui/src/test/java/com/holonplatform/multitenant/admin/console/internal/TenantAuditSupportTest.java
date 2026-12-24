package com.holonplatform.multitenant.admin.console.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import com.holonplatform.multitenant.admin.console.AuditEntrySummary;
import com.holonplatform.multitenant.admin.console.AuditVerificationSummary;
import com.holonplatform.multitenant.audit.AuditAction;
import com.holonplatform.multitenant.audit.AuditEntry;
import com.holonplatform.multitenant.audit.AuditExportFormat;
import com.holonplatform.multitenant.audit.AuditExportService;
import com.holonplatform.multitenant.audit.AuditIntegrityService;
import com.holonplatform.multitenant.audit.AuditIntegrityVerification;
import com.holonplatform.multitenant.audit.AuditSeverity;
import com.holonplatform.multitenant.audit.TenantAuditService;

import org.junit.jupiter.api.Test;

/**
 * The adapter between the audit module and the console's own records.
 *
 * <p>What matters here is that no audit type leaves the module and that the export is a closed set:
 * the screens offer two formats, and a name the audit module does not write is refused rather than
 * passed on.
 */
class TenantAuditSupportTest {

	private final TenantAuditService auditService = mock(TenantAuditService.class);
	private final AuditIntegrityService integrityService = mock(AuditIntegrityService.class);
	private final AuditExportService exportService = mock(AuditExportService.class);
	private final TenantAuditSupport support = new TenantAuditSupport(auditService, integrityService, exportService);

	@Test
	void entries_areTranslatedIntoTheConsolesOwnRecord() {
		when(auditService.findByTenant("acme", 0, 2)).thenReturn(List.of(AuditEntry.builder("acme",
				AuditAction.TENANT_SUSPENDED).actor("ops@acme.example").resourceType("Tenant").resourceId("acme")
				.description("Suspended for an unpaid invoice").ipAddress("10.0.0.1")
				.severity(AuditSeverity.WARNING).build()));

		List<AuditEntrySummary> entries = support.entries("acme", 0, 2);

		assertThat(entries).singleElement().satisfies(entry -> {
			assertThat(entry.action()).isEqualTo("TENANT_SUSPENDED");
			assertThat(entry.severity()).isEqualTo("WARNING");
			assertThat(entry.actor()).isEqualTo("ops@acme.example");
			assertThat(entry.resourceType()).isEqualTo("Tenant");
			assertThat(entry.description()).isEqualTo("Suspended for an unpaid invoice");
			// An entry that was never hashed is reported as such rather than as a verified one.
			assertThat(entry.hashed()).isFalse();
		});
	}

	@Test
	void verification_isReportedWithItsCounts() {
		when(integrityService.verify("acme")).thenReturn(
				AuditIntegrityVerification.broken(9L, 8L, 1L, 42L, "entry hash does not match its contents", "GENESIS"));

		AuditVerificationSummary verification = support.verify("acme");

		assertThat(verification.valid()).isFalse();
		assertThat(verification.entriesScanned()).isEqualTo(9L);
		assertThat(verification.hashedEntries()).isEqualTo(8L);
		assertThat(verification.unhashedEntries()).isEqualTo(1L);
		assertThat(verification.firstInvalidEntryId()).isEqualTo(42L);
		assertThat(verification.reason()).isEqualTo("entry hash does not match its contents");
	}

	@Test
	void export_writesEveryEntryThroughTheStreamingApi() throws Exception {
		org.mockito.Mockito.doAnswer(invocation -> {
			((OutputStream) invocation.getArgument(2)).write("{\"action\":\"LOGIN\"}\n"
					.getBytes(StandardCharsets.UTF_8));
			return null;
		}).when(exportService).export(eq("acme"), eq(AuditExportFormat.JSONL), any());

		AuditSupport.AuditExport export = support.export("acme", "jsonl");

		assertThat(export.fileName()).isEqualTo("audit-acme.jsonl");
		assertThat(export.contentType()).isEqualTo("application/x-ndjson; charset=utf-8");
		assertThat(new String(export.content(), StandardCharsets.UTF_8)).isEqualTo("{\"action\":\"LOGIN\"}\n");
		verify(exportService).export(eq("acme"), eq(AuditExportFormat.JSONL), any());
	}

	@Test
	void export_refusesAFormatTheAuditModuleDoesNotWrite() {
		assertThatThrownBy(() -> support.export("acme", "PDF"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("JSONL");
		org.mockito.Mockito.verifyNoInteractions(exportService);
	}

	@Test
	void aSeverityFilterReadsTheFilteredTrailAndCountsIt() {
		when(auditService.findByTenantAndSeverity("acme", AuditSeverity.WARNING, 0, 2)).thenReturn(List.of(
				AuditEntry.builder("acme", AuditAction.TENANT_SUSPENDED).actor("ops@acme.example")
						.severity(AuditSeverity.WARNING).build()));
		when(auditService.countBySeverity("acme", AuditSeverity.WARNING)).thenReturn(3L);

		assertThat(support.entries("acme", "warning", null, 0, 2)).hasSize(1);
		assertThat(support.count("acme", "warning", null)).contains(3L);
	}

	@Test
	void anActionFilterReadsTheFilteredTrailAndHasNoCount() {
		when(auditService.findByTenantAndAction("acme", AuditAction.LOGIN, 0, 2)).thenReturn(List.of(
				AuditEntry.builder("acme", AuditAction.LOGIN).actor("ops@acme.example").build()));

		assertThat(support.entries("acme", null, "LOGIN", 0, 2)).hasSize(1);
		// The audit module counts a severity, not an action: an unknown total stays unknown.
		assertThat(support.count("acme", null, "LOGIN")).isEmpty();
		verify(auditService, never()).count(anyString());
	}

	@Test
	void bothFiltersAreRefusedBeforeAnythingIsRead() {
		assertThatThrownBy(() -> support.entries("acme", "WARNING", "LOGIN", 0, 2))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("not by both");
		assertThatThrownBy(() -> support.count("acme", "WARNING", "LOGIN"))
				.isInstanceOf(IllegalArgumentException.class);
		verifyNoInteractions(auditService);
	}

	@Test
	void aFilterTheAuditModuleDoesNotRecordIsRefused() {
		assertThatThrownBy(() -> support.entries("acme", "FATAL", null, 0, 2))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("INFO");
		assertThatThrownBy(() -> support.entries("acme", null, "NOPE", 0, 2))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("NOPE");
		verifyNoInteractions(auditService);
	}

	@Test
	void theFilterNamesComeFromTheAuditModule() {
		assertThat(support.severityNames()).containsExactly("INFO", "WARNING", "CRITICAL");
		assertThat(support.actionNames()).contains("LOGIN", "TENANT_SUSPENDED");
	}

	@Test
	void anAdapterWithoutItsServicesIsNotAvailable() {
		assertThat(new TenantAuditSupport(null, integrityService, exportService).available()).isFalse();
		assertThat(new TenantAuditSupport(auditService, null, exportService).available()).isFalse();
		assertThat(new TenantAuditSupport(auditService, integrityService, null).available()).isFalse();
		assertThat(support.available()).isTrue();
	}
}

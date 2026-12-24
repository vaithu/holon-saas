package com.holonplatform.multitenant.admin.console.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import javax.sql.DataSource;

import com.holonplatform.core.property.PathProperty;
import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.core.query.QuerySort;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.admin.console.AuditEntrySummary;
import com.holonplatform.multitenant.admin.console.AuditVerificationSummary;
import com.holonplatform.multitenant.admin.console.InvoiceSummary;
import com.holonplatform.multitenant.admin.console.SubscriptionSummary;
import com.holonplatform.multitenant.admin.console.TenantConsoleAuthorizer;
import com.holonplatform.multitenant.admin.console.TenantConsoleFilter;
import com.holonplatform.multitenant.admin.console.TenantProvisioningForm;
import com.holonplatform.multitenant.admin.console.TenantSuspensionAttributes;
import com.holonplatform.multitenant.admin.lifecycle.TenantLifecycleProperties;
import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingRequest;
import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingService;
import com.holonplatform.multitenant.admin.service.TenantAdminService;
import com.holonplatform.multitenant.lifecycle.OffboardingState;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleSnapshot;
import com.holonplatform.multitenant.onboarding.TenantOnboardingRequest;
import com.holonplatform.multitenant.onboarding.TenantOnboardingResult;
import com.holonplatform.multitenant.onboarding.TenantOnboardingService;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The console service against a real H2 registry.
 *
 * <p>The queries are the point of this test: the translation of the closed filter set, the order,
 * the paging and the position lookup are what the screens rely on, and a mock of the registry
 * would prove none of it. The platform services are mocked - their own behaviour is covered by
 * their modules - so what is verified here is what the console adds: authorization first, the
 * translation, and the rules that keep the lifecycle actions and the registry edits apart.
 *
 * <p>Every test runs inside the Spring context that owns the database: the service holds the
 * context's entity manager, and reading through it after the context has closed would prove
 * nothing.
 */
class DefaultTenantConsoleServiceTest {

	// The console's declared order is display name, then tenant id, as the database collates
	// them: digits before letters, so "50% Off Ltd" and "500 Percent Ltd" come before "Acme
	// Corporation", and the tenant with no name reads as its id and sorts last.
	private static final List<TenantDetails> SEED = List.of(
			tenant("acme", "Acme Corporation", TenantPlan.PROFESSIONAL, TenantStatus.ACTIVE),
			tenant("aperture", "Aperture Science", TenantPlan.FREE, TenantStatus.ACTIVE),
			tenant("cyberdyne", "Cyberdyne Systems", TenantPlan.PROFESSIONAL, TenantStatus.PROVISIONING),
			tenant("fifty", "50% Off Ltd", TenantPlan.FREE, TenantStatus.ACTIVE),
			tenant("fivehundred", "500 Percent Ltd", TenantPlan.FREE, TenantStatus.ACTIVE),
			tenant("globex", "Globex Inc", TenantPlan.ENTERPRISE, TenantStatus.SUSPENDED),
			tenant("initech", "Initech", TenantPlan.STARTER, TenantStatus.ACTIVE),
			tenant("soylent", "Soylent Corp", TenantPlan.FREE, TenantStatus.DELETED),
			tenant("stark", "Stark Industries", TenantPlan.ENTERPRISE, TenantStatus.ACTIVE),
			tenant("umbrella", "Umbrella Health", TenantPlan.PROFESSIONAL, TenantStatus.SUSPENDED),
			tenant("wayne", "Wayne Enterprises", TenantPlan.ENTERPRISE, TenantStatus.PROVISIONING),
			// No display name: the console reads the id instead, and the id sorts last.
			tenant("zeta", null, TenantPlan.FREE, TenantStatus.SUSPENDED));

	// ── the list contract ────────────────────────────────────────────────────────────────

	@Test
	void fetch_readsOneChunkInTheDeclaredOrder() {
		console(operation -> {
		}, fixture -> {
			List<String> all = fixture.service().fetch(0, 50, null, null, null).map(TenantDetails::getTenantId)
					.toList();
			List<String> ids = fixture.service().fetch(2, 3, null, null, null).map(TenantDetails::getTenantId).toList();

			assertThat(all).containsExactly("fifty", "fivehundred", "acme", "aperture", "cyberdyne", "globex",
					"initech", "soylent", "stark", "umbrella", "wayne", "zeta");
			assertThat(ids).containsExactly("acme", "aperture", "cyberdyne");
		});
	}

	@Test
	void fetch_appliesTheStatusAndPlanChips() {
		console(operation -> {
		}, fixture -> {
			List<String> suspended = fixture.service()
					.fetch(0, 50, null, TenantConsoleFilter.status(TenantStatus.SUSPENDED), null)
					.map(TenantDetails::getTenantId)
					.toList();
			List<String> professional = fixture.service()
					.fetch(0, 50, null, TenantConsoleFilter.plan(TenantPlan.PROFESSIONAL), null)
					.map(TenantDetails::getTenantId)
					.toList();

			assertThat(suspended).containsExactly("globex", "umbrella", "zeta");
			assertThat(professional).containsExactly("acme", "cyberdyne", "umbrella");
		});
	}

	@Test
	void fetch_searchesNameAndIdCaseInsensitively() {
		console(operation -> {
		}, fixture -> {
			List<String> byName = fixture.service().fetch(0, 50, "CORPORATION", null, null)
					.map(TenantDetails::getTenantId).toList();
			List<String> byId = fixture.service().fetch(0, 50, "INITECH", null, null)
					.map(TenantDetails::getTenantId).toList();

			assertThat(byName).containsExactly("acme");
			assertThat(byId).containsExactly("initech");
		});
	}

	@Test
	void fetch_treatsWildcardsAsText() {
		console(operation -> {
		}, fixture -> {
			// "50%" must not behave like the LIKE wildcard it contains: a search that widened
			// itself would show an operator rows they did not ask for.
			List<String> ids = fixture.service().fetch(0, 50, "50%", null, null)
					.map(TenantDetails::getTenantId).toList();

			assertThat(ids).containsExactly("fifty");
		});
	}

	@Test
	void fetch_refusesAFilterItDoesNotDeclare() {
		console(operation -> {
		}, fixture -> {
			QueryFilter foreign = new QueryFilter() {

				private static final long serialVersionUID = 1L;

				@Override
				public void validate() {
				}
			};

			assertThatThrownBy(() -> fixture.service().fetch(0, 10, null, foreign, null))
					.isInstanceOf(IllegalArgumentException.class)
					.hasMessageContaining("accepts only");
		});
	}

	@Test
	void fetch_refusesASort() {
		console(operation -> {
		}, fixture -> assertThatThrownBy(() -> fixture.service().fetch(0, 10, null, null,
				QuerySort.asc(PathProperty.create("name", String.class))))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("does not sort"));
	}

	@Test
	void count_countsTheFilterWithoutTheSearchText() {
		console(operation -> {
		}, fixture -> {
			assertThat(fixture.service().count(null)).isEqualTo(SEED.size());
			assertThat(fixture.service().count(TenantConsoleFilter.status(TenantStatus.ACTIVE))).isEqualTo(6);
			assertThat(fixture.service().count(TenantConsoleFilter.of(TenantStatus.ACTIVE, TenantPlan.FREE)))
					.isEqualTo(3);
		});
	}

	@Test
	void positionOf_countsTheRowsBeforeTheItem() {
		console(operation -> {
		}, fixture -> {
			TenantDetails cyberdyne = tenant("cyberdyne", "Cyberdyne Systems", TenantPlan.PROFESSIONAL,
					TenantStatus.PROVISIONING);
			when(fixture.admin().findById("cyberdyne")).thenReturn(Optional.of(cyberdyne));

			assertThat(fixture.service().positionOf(cyberdyne, null, null, null)).isEqualTo(4);
			assertThat(fixture.service().positionOf(cyberdyne, null,
					TenantConsoleFilter.status(TenantStatus.PROVISIONING), null)).isEqualTo(0);
			assertThat(fixture.service().positionOf(cyberdyne, "systems", null, null)).isEqualTo(0);
			assertThat(fixture.service().positionOf(null, null, null, null)).isNull();
		});
	}

	@Test
	void findFirst_readsTheFirstRowOfTheDeclaredOrder() {
		console(operation -> {
		}, fixture -> assertThat(fixture.service().findFirst()).get().extracting(TenantDetails::getTenantId)
				.isEqualTo("fifty"));
	}

	@Test
	void everyReadAsksTheAuthorizerFirst() {
		console(operation -> {
			throw new SecurityException("denied: " + operation);
		}, fixture -> {
			assertThatThrownBy(() -> fixture.service().fetch(0, 10, null, null, null))
					.isInstanceOf(SecurityException.class);
			assertThatThrownBy(() -> fixture.service().count(null)).isInstanceOf(SecurityException.class);
			assertThatThrownBy(() -> fixture.service().findById("acme")).isInstanceOf(SecurityException.class);
			verify(fixture.admin(), never()).findById(anyString());
		});
	}

	// ── provisioning and registry edits ──────────────────────────────────────────────────

	@Test
	void provision_handsTheOnboardingServiceTheSixFields() {
		console(operation -> {
		}, fixture -> {
			when(fixture.onboarding().onboard(any())).thenReturn(TenantOnboardingResult
					.success(tenant("newco", "New Co", TenantPlan.STARTER, TenantStatus.ACTIVE)));
			TenantProvisioningForm form = new TenantProvisioningForm();
			form.setTenantId("  newco  ");
			form.setName("New Co");
			form.setPlan(TenantPlan.STARTER);
			form.setAdminEmail("admin@newco.example");
			form.setLocale("en-US");
			form.setTimezone("UTC");

			TenantOnboardingResult result = fixture.service().provision(form);

			assertThat(result.success()).isTrue();
			ArgumentCaptor<TenantOnboardingRequest> request = ArgumentCaptor.forClass(TenantOnboardingRequest.class);
			verify(fixture.onboarding()).onboard(request.capture());
			assertThat(request.getValue().tenantId()).isEqualTo("newco");
			assertThat(request.getValue().name()).isEqualTo("New Co");
			assertThat(request.getValue().plan()).isEqualTo(TenantPlan.STARTER);
			assertThat(request.getValue().adminEmail()).isEqualTo("admin@newco.example");
			assertThat(request.getValue().locale()).isEqualTo("en-US");
			assertThat(request.getValue().timezone()).isEqualTo("UTC");
		});
	}

	@Test
	void provision_refusesABlankTenantId() {
		console(operation -> {
		}, fixture -> {
			TenantProvisioningForm form = new TenantProvisioningForm();
			form.setTenantId("   ");
			form.setPlan(TenantPlan.FREE);

			assertThatThrownBy(() -> fixture.service().provision(form)).isInstanceOf(IllegalArgumentException.class);
			verify(fixture.onboarding(), never()).onboard(any());
		});
	}

	@Test
	void update_savesTheEditableFields() {
		console(operation -> {
		}, fixture -> {
			TenantDetails stored = tenant("acme", "Acme Corporation", TenantPlan.PROFESSIONAL, TenantStatus.ACTIVE);
			when(fixture.admin().findById("acme")).thenReturn(Optional.of(stored));
			when(fixture.admin().save(any())).thenAnswer(invocation -> invocation.getArgument(0));
			TenantDetails edited = stored.toBuilder().name("Acme Corp").locale("en-GB").build();

			TenantDetails saved = fixture.service().update(edited);

			assertThat(saved.getName()).isEqualTo("Acme Corp");
			verify(fixture.admin()).save(edited);
		});
	}

	@Test
	void update_refusesToWriteThePlanOrTheStatus() {
		console(operation -> {
		}, fixture -> {
			TenantDetails stored = tenant("acme", "Acme Corporation", TenantPlan.PROFESSIONAL, TenantStatus.ACTIVE);
			when(fixture.admin().findById("acme")).thenReturn(Optional.of(stored));

			assertThatThrownBy(() -> fixture.service().update(stored.toBuilder().plan(TenantPlan.ENTERPRISE).build()))
					.isInstanceOf(IllegalStateException.class)
					.hasMessageContaining("lifecycle actions");
			assertThatThrownBy(() -> fixture.service().update(stored.toBuilder().status(TenantStatus.SUSPENDED).build()))
					.isInstanceOf(IllegalStateException.class);
			verify(fixture.admin(), never()).save(any());
		});
	}

	// ── suspension ───────────────────────────────────────────────────────────────────────

	@Test
	void suspend_recordsTheReasonNextToTheStatus() {
		console(operation -> {
		}, fixture -> {
			TenantDetails stored = tenant("acme", "Acme Corporation", TenantPlan.PROFESSIONAL, TenantStatus.ACTIVE);
			when(fixture.offboarding().status("acme")).thenReturn(Optional.empty());
			when(fixture.admin().suspend("acme")).thenReturn(stored.toBuilder().status(TenantStatus.SUSPENDED).build());
			when(fixture.admin().save(any())).thenAnswer(invocation -> invocation.getArgument(0));

			TenantDetails suspended = fixture.service().suspend("acme", "  unpaid invoice  ");

			assertThat(suspended.getStatus()).isEqualTo(TenantStatus.SUSPENDED);
			assertThat(suspended.getAttributes()).containsEntry(TenantSuspensionAttributes.REASON, "unpaid invoice");
			assertThat(suspended.getAttributes()).containsKey(TenantSuspensionAttributes.AT);
		});
	}

	@Test
	void suspend_requiresAReason() {
		console(operation -> {
		}, fixture -> {
			assertThatThrownBy(() -> fixture.service().suspend("acme", "  ")).isInstanceOf(IllegalArgumentException.class);
			verify(fixture.admin(), never()).suspend(anyString());
		});
	}

	@Test
	void activate_clearsTheRecordedReason() {
		console(operation -> {
		}, fixture -> {
			TenantDetails suspended = tenant("globex", "Globex Inc", TenantPlan.ENTERPRISE, TenantStatus.SUSPENDED)
					.toBuilder()
					.attribute(TenantSuspensionAttributes.REASON, "unpaid invoice")
					.attribute(TenantSuspensionAttributes.AT, "2026-01-01T00:00:00Z")
					.build();
			when(fixture.offboarding().status("globex")).thenReturn(Optional.empty());
			when(fixture.admin().activate("globex"))
					.thenReturn(suspended.toBuilder().status(TenantStatus.ACTIVE).build());
			when(fixture.admin().save(any())).thenAnswer(invocation -> invocation.getArgument(0));

			TenantDetails activated = fixture.service().activate("globex");

			assertThat(activated.getStatus()).isEqualTo(TenantStatus.ACTIVE);
			assertThat(activated.getAttributes()).doesNotContainKeys(TenantSuspensionAttributes.REASON,
					TenantSuspensionAttributes.AT);
		});
	}

	@Test
	void activate_refusesATenantThatIsBeingOffboarded() {
		console(operation -> {
		}, fixture -> {
			when(fixture.offboarding().status("globex"))
					.thenReturn(Optional.of(TenantLifecycleSnapshot.builder("globex", OffboardingState.SUSPENDING).build()));

			assertThatThrownBy(() -> fixture.service().activate("globex"))
					.isInstanceOf(IllegalStateException.class)
					.hasMessageContaining("offboarding");
			verify(fixture.admin(), never()).activate(anyString());
		});
	}

	// ── offboarding and plan change ──────────────────────────────────────────────────────

	@Test
	void terminate_requiresAReason() {
		console(operation -> {
		}, fixture -> {
			assertThatThrownBy(() -> fixture.service().terminate(TenantOffboardingRequest.builder("acme").build()))
					.isInstanceOf(IllegalArgumentException.class);
			verify(fixture.offboarding(), never()).terminate(any());
		});
	}

	@Test
	void terminate_passesTheRequestToTheOffboardingService() {
		console(operation -> {
		}, fixture -> {
			TenantLifecycleSnapshot terminated = TenantLifecycleSnapshot.builder("acme", OffboardingState.TERMINATED)
					.build();
			when(fixture.offboarding().terminate(any())).thenReturn(terminated);
			TenantOffboardingRequest request = TenantOffboardingRequest.builder("acme").reason("contract ended").build();

			assertThat(fixture.service().terminate(request)).isSameAs(terminated);
			verify(fixture.offboarding()).terminate(request);
		});
	}

	@Test
	void planChange_isRefusedWhenBillingIsAbsent() {
		console(operation -> {
		}, fixture -> {
			assertThat(fixture.service().planChangeSupported()).isFalse();
			assertThat(fixture.service().subscription("acme")).isEmpty();
			assertThat(fixture.service().previewPlanChange("acme", TenantPlan.ENTERPRISE)).isEmpty();
			assertThatThrownBy(() -> fixture.service().changePlan("acme", TenantPlan.ENTERPRISE))
					.isInstanceOf(IllegalStateException.class);
		});
	}

	// ── audit trail ───────────────────────────────────────────────────────────────────────

	@Test
	void audit_isAbsentWhenTheModuleIsMissing() {
		console(operation -> {
		}, fixture -> {
			assertThat(fixture.service().auditSupported()).isFalse();
			assertThat(fixture.service().auditEntries("acme", 0, 10)).isEmpty();
			assertThat(fixture.service().auditEntryCount("acme")).isZero();
			assertThat(fixture.service().auditExport("acme", "JSONL")).isEmpty();
			assertThatThrownBy(() -> fixture.service().verifyAuditChain("acme"))
					.isInstanceOf(IllegalStateException.class);
		});
	}

	@Test
	void audit_readsTheTrailOfTheTenantItIsAskedFor() {
		RecordingAudit audit = new RecordingAudit();
		console(operation -> {
		}, audit, fixture -> {
			when(fixture.admin().findById("acme")).thenReturn(Optional.of(
					tenant("acme", "Acme Corporation", TenantPlan.PROFESSIONAL, TenantStatus.ACTIVE)));

			List<AuditEntrySummary> entries = fixture.service().auditEntries("acme", 0, 2);
			assertThat(fixture.service().auditEntryCount("acme")).isEqualTo(7L);
			assertThat(fixture.service().verifyAuditChain("acme").valid()).isTrue();
			assertThat(fixture.service().auditExport("acme", "CSV")).isPresent();

			assertThat(entries).singleElement().satisfies(entry -> {
				assertThat(entry.action()).isEqualTo("TENANT_SUSPENDED");
				assertThat(entry.hashed()).isTrue();
			});
			// Every call names the tenant the console was asked about: the audit tables live in the
			// tenant's own schema, so a call bound to anything else would read another tenant's trail.
			assertThat(audit.asked).containsExactly("entries:acme:0:2", "count:acme", "verify:acme", "export:acme:CSV");
		});
	}

	@Test
	void audit_narrowsTheTrailWithOneFilterAndSaysWhenTheTotalIsUnknown() {
		RecordingAudit audit = new RecordingAudit();
		console(operation -> {
		}, audit, fixture -> {
			when(fixture.admin().findById("acme")).thenReturn(Optional.of(
					tenant("acme", "Acme Corporation", TenantPlan.PROFESSIONAL, TenantStatus.ACTIVE)));

			// The names come from the audit module rather than from a copy of its enums.
			assertThat(fixture.service().auditSeverities()).containsExactly("INFO", "WARNING", "CRITICAL");
			assertThat(fixture.service().auditActions()).contains("LOGIN");

			assertThat(fixture.service().auditEntries("acme", "WARNING", null, 0, 5)).hasSize(1);
			assertThat(fixture.service().auditEntryCount("acme", "WARNING", null)).contains(7L);
			// The audit module cannot count an action: the console reports the total as unknown
			// rather than answering with the whole trail's count.
			assertThat(fixture.service().auditEntryCount("acme", null, "LOGIN")).isEmpty();

			assertThat(audit.asked).contains("entries:acme:WARNING:null:0:5", "count:acme:WARNING:null",
					"count:acme:null:LOGIN");
		});
	}

	@Test
	void audit_asksTheAuthorizerBeforeAFilteredRead() {
		RecordingAudit audit = new RecordingAudit();
		console(operation -> {
			throw new SecurityException("denied: " + operation);
		}, audit, fixture -> {
			assertThatThrownBy(() -> fixture.service().auditEntries("acme", "WARNING", null, 0, 10))
					.isInstanceOf(SecurityException.class);
			assertThatThrownBy(() -> fixture.service().auditEntryCount("acme", null, "LOGIN"))
					.isInstanceOf(SecurityException.class);
			assertThatThrownBy(() -> fixture.service().auditActions()).isInstanceOf(SecurityException.class);
			assertThat(audit.asked).isEmpty();
		});
	}

	@Test
	void audit_asksTheAuthorizerFirst() {
		RecordingAudit audit = new RecordingAudit();
		console(operation -> {
			throw new SecurityException("denied: " + operation);
		}, audit, fixture -> {
			assertThatThrownBy(() -> fixture.service().auditEntries("acme", 0, 10))
					.isInstanceOf(SecurityException.class);
			assertThatThrownBy(() -> fixture.service().auditEntryCount("acme"))
					.isInstanceOf(SecurityException.class);
			assertThatThrownBy(() -> fixture.service().verifyAuditChain("acme"))
					.isInstanceOf(SecurityException.class);
			assertThatThrownBy(() -> fixture.service().auditExport("acme", "JSONL"))
					.isInstanceOf(SecurityException.class);
			assertThat(audit.asked).isEmpty();
		});
	}

	@Test
	void audit_readsNothingForATenantThatNoLongerExists() {
		RecordingAudit audit = new RecordingAudit();
		console(operation -> {
		}, audit, fixture -> {
			assertThat(fixture.service().auditEntries("ghost", 0, 10)).isEmpty();
			assertThat(fixture.service().auditEntryCount("ghost")).isZero();
			assertThat(fixture.service().auditExport("ghost", "JSONL")).isEmpty();
			assertThatThrownBy(() -> fixture.service().verifyAuditChain("ghost"))
					.isInstanceOf(IllegalArgumentException.class);
			assertThat(audit.asked).isEmpty();
		});
	}

	/** An audit module that records what it was asked, so the console's translation can be checked. */
	private static final class RecordingAudit implements AuditSupport {

		private final List<String> asked = new ArrayList<>();

		@Override
		public boolean available() {
			return true;
		}

		@Override
		public List<AuditEntrySummary> entries(String tenantId, int offset, int limit) {
			asked.add("entries:" + tenantId + ":" + offset + ":" + limit);
			return List.of(new AuditEntrySummary(1L, "TENANT_SUSPENDED", "WARNING", "ops@acme.example", "Tenant",
					tenantId, "Suspended for an unpaid invoice", "10.0.0.1",
					Instant.parse("2026-01-01T00:00:00Z"), true));
		}

		@Override
		public long count(String tenantId) {
			asked.add("count:" + tenantId);
			return 7L;
		}

		@Override
		public List<String> actionNames() {
			return List.of("TENANT_SUSPENDED", "LOGIN");
		}

		@Override
		public List<String> severityNames() {
			return List.of("INFO", "WARNING", "CRITICAL");
		}

		@Override
		public List<AuditEntrySummary> entries(String tenantId, String severity, String action, int offset,
				int limit) {
			asked.add("entries:" + tenantId + ":" + severity + ":" + action + ":" + offset + ":" + limit);
			return List.of(new AuditEntrySummary(1L, "TENANT_SUSPENDED", "WARNING", "ops@acme.example", "Tenant",
					tenantId, "Suspended for an unpaid invoice", "10.0.0.1",
					Instant.parse("2026-01-01T00:00:00Z"), true));
		}

		@Override
		public Optional<Long> count(String tenantId, String severity, String action) {
			asked.add("count:" + tenantId + ":" + severity + ":" + action);
			// The audit module counts a severity, not an action.
			return action != null ? Optional.empty() : Optional.of(7L);
		}

		@Override
		public AuditVerificationSummary verify(String tenantId) {
			asked.add("verify:" + tenantId);
			return new AuditVerificationSummary(true, 7L, 7L, 0L, null, null, "GENESIS");
		}

		@Override
		public AuditExport export(String tenantId, String format) {
			asked.add("export:" + tenantId + ":" + format);
			return new AuditExport("audit-" + tenantId + ".jsonl", "application/x-ndjson; charset=utf-8",
					"{}".getBytes(StandardCharsets.UTF_8));
		}
	}

	// ── subscription and invoices ────────────────────────────────────────────────────────

	@Test
	void billing_readsTheInvoicesAndCancelsTheSubscriptionOfTheTenantItIsAskedFor() {
		RecordingBilling billing = new RecordingBilling();
		console(operation -> {
		}, null, billing, fixture -> {
			when(fixture.admin().findById("acme")).thenReturn(Optional.of(
					tenant("acme", "Acme Corporation", TenantPlan.PROFESSIONAL, TenantStatus.ACTIVE)));

			assertThat(fixture.service().billingSupported()).isTrue();
			assertThat(fixture.service().invoices("acme", 0, 5)).singleElement()
					.satisfies(invoice -> assertThat(invoice.status()).isEqualTo("OPEN"));
			assertThat(fixture.service().invoiceCount("acme")).isEqualTo(2L);
			assertThat(fixture.service().cancelSubscription("acme").status()).isEqualTo("CANCELLED");

			// Every call names the tenant the console was asked about: subscriptions and invoices
			// live in the tenant's own schema.
			assertThat(billing.asked).containsExactly("invoices:acme:0:5", "count:acme", "cancel:acme");
		});
	}

	@Test
	void billing_isAbsentWhenTheModuleIsMissing() {
		console(operation -> {
		}, fixture -> {
			assertThat(fixture.service().billingSupported()).isFalse();
			assertThat(fixture.service().invoices("acme", 0, 10)).isEmpty();
			assertThat(fixture.service().invoiceCount("acme")).isZero();
			assertThatThrownBy(() -> fixture.service().cancelSubscription("acme"))
					.isInstanceOf(IllegalStateException.class);
		});
	}

	@Test
	void billing_asksTheAuthorizerBeforeItCancels() {
		RecordingBilling billing = new RecordingBilling();
		console(operation -> {
			throw new SecurityException("denied: " + operation);
		}, null, billing, fixture -> {
			assertThatThrownBy(() -> fixture.service().cancelSubscription("acme"))
					.isInstanceOf(SecurityException.class);
			assertThatThrownBy(() -> fixture.service().invoices("acme", 0, 10))
					.isInstanceOf(SecurityException.class);
			assertThat(billing.asked).isEmpty();
		});
	}

	/** A billing module that records what it was asked, so the console's translation can be checked. */
	private static final class RecordingBilling implements BillingSupport {

		private final List<String> asked = new ArrayList<>();

		@Override
		public boolean available() {
			return true;
		}

		@Override
		public Optional<SubscriptionSummary> subscription(String tenantId) {
			asked.add("subscription:" + tenantId);
			return Optional.of(new SubscriptionSummary(tenantId, TenantPlan.PROFESSIONAL, "ACTIVE", null, null, null,
					null));
		}

		@Override
		public List<InvoiceSummary> invoices(String tenantId, int offset, int limit) {
			asked.add("invoices:" + tenantId + ":" + offset + ":" + limit);
			return List.of(new InvoiceSummary("inv-1", tenantId, new java.math.BigDecimal("49.00"), "EUR", "OPEN",
					Instant.parse("2026-01-01T00:00:00Z"), null, "ext-1"));
		}

		@Override
		public long invoiceCount(String tenantId) {
			asked.add("count:" + tenantId);
			return 2L;
		}

		@Override
		public SubscriptionSummary cancel(String tenantId) {
			asked.add("cancel:" + tenantId);
			return new SubscriptionSummary(tenantId, TenantPlan.PROFESSIONAL, "CANCELLED", null, null, null,
					Instant.parse("2026-02-01T00:00:00Z"));
		}
	}

	// ── support ──────────────────────────────────────────────────────────────────────────

	private record Fixture(DefaultTenantConsoleService service, TenantAdminService admin,
			TenantOnboardingService onboarding, TenantOffboardingService offboarding) {
	}

	/** Runs the test body against a real H2 registry, inside the context that owns it. */
	private static void console(TenantConsoleAuthorizer authorizer, Consumer<Fixture> body) {
		console(authorizer, null, null, body);
	}

	private static void console(TenantConsoleAuthorizer authorizer, AuditSupport audit, Consumer<Fixture> body) {
		console(authorizer, audit, null, body);
	}

	private static void console(TenantConsoleAuthorizer authorizer, AuditSupport audit, BillingSupport billing,
			Consumer<Fixture> body) {
		SimpleDriverDataSource dataSource = new SimpleDriverDataSource();
		dataSource.setDriverClass(org.h2.Driver.class);
		dataSource.setUrl("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
		dataSource.setUsername("sa");
		dataSource.setPassword("");
		createSchema(dataSource);

		new ApplicationContextRunner()
				.withConfiguration(AutoConfigurations.of(
						com.holonplatform.jpa.spring.boot.JpaAutoConfiguration.class,
						org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration.class,
						org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration.class,
						org.springframework.boot.autoconfigure.aop.AopAutoConfiguration.class))
				.withUserConfiguration(EntityScanConfig.class)
				.withBean(DataSource.class, () -> dataSource)
				.withPropertyValues("spring.jpa.hibernate.ddl-auto=none", "spring.jpa.open-in-view=false",
						"spring.jpa.properties.jakarta.persistence.validation.mode=none",
						"spring.jpa.properties.hibernate.integration.beanvalidation=false")
				.run(ctx -> {
					assertThat(ctx).hasNotFailed();
					EntityManager entityManager = ctx.getBean(EntityManager.class);
					new TransactionTemplate(ctx.getBean(PlatformTransactionManager.class))
							.executeWithoutResult(status -> SEED.forEach(entityManager::persist));

					TenantAdminService admin = mock(TenantAdminService.class);
					TenantOnboardingService onboarding = mock(TenantOnboardingService.class);
					TenantOffboardingService offboarding = mock(TenantOffboardingService.class);
					body.accept(new Fixture(new DefaultTenantConsoleService(entityManager, admin, onboarding, offboarding,
							new TenantLifecycleProperties(), authorizer, null, null, audit, billing), admin, onboarding,
							offboarding));
				});
	}

	/** The platform tables, exactly as the demo's platform migration creates them. */
	private static void createSchema(DataSource dataSource) {
		try (java.sql.Connection connection = dataSource.getConnection();
				java.sql.Statement statement = connection.createStatement()) {
			statement.execute("CREATE TABLE tenant ("
					+ "tenant_id VARCHAR(64) NOT NULL PRIMARY KEY, "
					+ "name VARCHAR(255), plan VARCHAR(32) NOT NULL, status VARCHAR(32) NOT NULL, "
					+ "locale VARCHAR(32), timezone VARCHAR(64), theme VARCHAR(64))");
			statement.execute("CREATE TABLE tenant_features ("
					+ "tenant_id VARCHAR(64) NOT NULL REFERENCES tenant (tenant_id), "
					+ "feature_key VARCHAR(100) NOT NULL, PRIMARY KEY (tenant_id, feature_key))");
			statement.execute("CREATE TABLE tenant_attributes ("
					+ "tenant_id VARCHAR(64) NOT NULL REFERENCES tenant (tenant_id), "
					+ "attr_key VARCHAR(255) NOT NULL, attr_value TEXT, PRIMARY KEY (tenant_id, attr_key))");
		} catch (java.sql.SQLException e) {
			throw new IllegalStateException("Failed to create the test schema", e);
		}
	}

	private static TenantDetails tenant(String id, String name, TenantPlan plan, TenantStatus status) {
		return TenantDetails.builder(id).name(name).plan(plan).status(status).locale("en-US").timezone("UTC").build();
	}

	@EntityScan("com.holonplatform.multitenant")
	static class EntityScanConfig {
	}
}

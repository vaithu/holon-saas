package com.holonplatform.multitenant.admin.console.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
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
import com.holonplatform.multitenant.admin.console.DunningSummary;
import com.holonplatform.multitenant.admin.console.InvoiceSummary;
import com.holonplatform.multitenant.admin.console.PaymentMethodForm;
import com.holonplatform.multitenant.admin.console.PaymentProfileSummary;
import com.holonplatform.multitenant.admin.console.PaymentRefundSummary;
import com.holonplatform.multitenant.admin.console.QuotaSummary;
import com.holonplatform.multitenant.admin.console.SubscriptionSummary;
import com.holonplatform.multitenant.admin.console.TenantAttention;
import com.holonplatform.multitenant.admin.console.TenantRetention;
import com.holonplatform.multitenant.admin.console.TenantConsoleAuthorizer;
import com.holonplatform.multitenant.admin.console.TenantConsoleFilter;
import com.holonplatform.multitenant.admin.console.TenantProvisioningForm;
import com.holonplatform.multitenant.admin.console.TenantSuspensionAttributes;
import com.holonplatform.multitenant.admin.lifecycle.TenantLifecycleProperties;
import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingRequest;
import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingService;
import com.holonplatform.multitenant.admin.service.TenantAdminService;
import com.holonplatform.multitenant.lifecycle.OffboardingState;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleAttributes;
import com.holonplatform.multitenant.job.JobRunRecorder;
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
	//
	// Built afresh for every context on purpose: the rows are persisted, and Hibernate replaces
	// the collections of a persisted instance with its own, so a list of instances shared between
	// contexts would carry one context's collection state into the next and silently drop the
	// attributes of the tenants that carry them.
	private static List<TenantDetails> seed() {
		return List.of(
			tenant("acme", "Acme Corporation", TenantPlan.PROFESSIONAL, TenantStatus.ACTIVE),
			tenant("aperture", "Aperture Science", TenantPlan.FREE, TenantStatus.ACTIVE),
			tenant("cyberdyne", "Cyberdyne Systems", TenantPlan.PROFESSIONAL, TenantStatus.PROVISIONING),
			tenant("fifty", "50% Off Ltd", TenantPlan.FREE, TenantStatus.ACTIVE),
			tenant("fivehundred", "500 Percent Ltd", TenantPlan.FREE, TenantStatus.ACTIVE),
			// A reversible suspension: the reason and the moment are recorded next to the status.
			withAttributes(tenant("globex", "Globex Inc", TenantPlan.ENTERPRISE, TenantStatus.SUSPENDED),
					TenantSuspensionAttributes.REASON, "unpaid invoice", TenantSuspensionAttributes.AT,
					"2026-01-01T00:00:00Z"),
			tenant("initech", "Initech", TenantPlan.STARTER, TenantStatus.ACTIVE),
			// Terminated and tombstoned, with the retention deadline the reaper will act on.
			withAttributes(tenant("soylent", "Soylent Corp", TenantPlan.FREE, TenantStatus.DELETED),
					TenantLifecycleAttributes.TOMBSTONE, "true",
					// The retention deadline is compared with the clock when a row is read, so the
					// fixture keeps it far enough ahead to stay "retention running" for good.
					TenantLifecycleAttributes.TERMINATED_AT, "2099-01-31T23:00:00Z",
					TenantLifecycleAttributes.PURGE_AFTER, "2099-03-01T00:00:00Z",
					TenantLifecycleAttributes.DISPOSITION, "DELETE", TenantLifecycleAttributes.RETENTION, "PT720H",
					TenantLifecycleAttributes.STAGE, "TERMINATED"),
			tenant("stark", "Stark Industries", TenantPlan.ENTERPRISE, TenantStatus.ACTIVE),
			// Offboarding is under way and the last attempt failed, so the termination can be resumed.
			withAttributes(tenant("umbrella", "Umbrella Health", TenantPlan.PROFESSIONAL, TenantStatus.SUSPENDED),
					TenantLifecycleAttributes.STATE, "TERMINATING", TenantLifecycleAttributes.STAGE, "EXPORTED",
					TenantLifecycleAttributes.FAILURE, "the export directory is not writable",
					TenantLifecycleAttributes.REQUESTED_AT, "2026-02-02T09:00:00Z",
					TenantLifecycleAttributes.SUSPENDED_AT, "2026-02-02T10:15:00Z"),
			tenant("wayne", "Wayne Enterprises", TenantPlan.ENTERPRISE, TenantStatus.PROVISIONING),
			// No display name: the console reads the id instead, and the id sorts last.
			tenant("zeta", null, TenantPlan.FREE, TenantStatus.SUSPENDED));
	}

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
			assertThat(fixture.service().count(null)).isEqualTo(seed().size());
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

	// ── tenants that need attention ───────────────────────────────────────────────────────

	@Test
	void attention_listsEveryTenantThatIsNotOperatingNormallyInTheDeclaredOrder() {
		console(operation -> {
		}, fixture -> {
			List<String> all = fixture.service().attention(0, 50, null, null, null)
					.map(TenantAttention::getTenantId)
					.toList();
			List<String> secondPage = fixture.service().attention(1, 2, null, null, null)
					.map(TenantAttention::getTenantId)
					.toList();

			assertThat(all).containsExactly("cyberdyne", "globex", "soylent", "umbrella", "wayne", "zeta");
			assertThat(secondPage).containsExactly("globex", "soylent");
		});
	}

	@Test
	void attention_readsWhatEachRecordSaysAndTheOneActionThatApplies() {
		console(operation -> {
		}, fixture -> {
			Map<String, TenantAttention> rows = fixture.service().attention(0, 50, null, null, null)
					.collect(Collectors.toMap(TenantAttention::getTenantId, row -> row));

			TenantAttention provisioning = rows.get("cyberdyne");
			assertThat(provisioning.kind()).isEqualTo(TenantAttention.Kind.PROVISIONING);
			assertThat(provisioning.next()).isEqualTo(TenantAttention.NextStep.RESUME_PROVISIONING);
			assertThat(provisioning.getSince()).isEqualTo("—");

			TenantAttention suspended = rows.get("globex");
			assertThat(suspended.kind()).isEqualTo(TenantAttention.Kind.SUSPENDED);
			assertThat(suspended.getWhy()).isEqualTo("Suspended: unpaid invoice");
			assertThat(suspended.getSince()).isEqualTo("2026-01-01 00:00 UTC");
			assertThat(suspended.next()).isEqualTo(TenantAttention.NextStep.ACTIVATE);

			TenantAttention offboarding = rows.get("umbrella");
			assertThat(offboarding.kind()).isEqualTo(TenantAttention.Kind.OFFBOARDING);
			assertThat(offboarding.getWhy()).isEqualTo("Offboarding is under way: TERMINATING, stage EXPORTED."
					+ " Last failure: the export directory is not writable");
			assertThat(offboarding.getSince()).isEqualTo("2026-02-02 10:15 UTC");
			assertThat(offboarding.next()).isEqualTo(TenantAttention.NextStep.RESUME_TERMINATION);

			TenantAttention terminated = rows.get("soylent");
			assertThat(terminated.kind()).isEqualTo(TenantAttention.Kind.TERMINATED);
			assertThat(terminated.getWhy()).isEqualTo(
					"Terminated and tombstoned; its data is purged after 2099-03-01T00:00:00Z.");
			assertThat(terminated.getSince()).isEqualTo("2099-01-31 23:00 UTC");
			assertThat(terminated.next()).isEqualTo(TenantAttention.NextStep.NONE);

			// A suspension with nothing recorded next to it must not read as if a reason existed.
			assertThat(rows.get("zeta").getWhy()).isEqualTo("Suspended; no reason was recorded.");
			assertThat(rows.get("zeta").getSince()).isEqualTo("—");
		});
	}

	@Test
	void attention_narrowsWithTheChipsAndCountsWhatItLists() {
		console(operation -> {
		}, fixture -> {
			List<String> suspended = fixture.service()
					.attention(0, 50, null, TenantConsoleFilter.status(TenantStatus.SUSPENDED), null)
					.map(TenantAttention::getTenantId)
					.toList();
			// A chip that asks for operating tenants selects nothing here: the screen never shows a
			// tenant that does not need attention, whatever the chip says.
			List<String> active = fixture.service()
					.attention(0, 50, null, TenantConsoleFilter.status(TenantStatus.ACTIVE), null)
					.map(TenantAttention::getTenantId)
					.toList();

			assertThat(suspended).containsExactly("globex", "umbrella", "zeta");
			assertThat(active).isEmpty();
			assertThat(fixture.service().attentionCount(null)).isEqualTo(6);
			assertThat(fixture.service().attentionCount(TenantConsoleFilter.status(TenantStatus.SUSPENDED))).isEqualTo(3);
			assertThat(fixture.service().attentionCount(TenantConsoleFilter.plan(TenantPlan.ENTERPRISE))).isEqualTo(2);
		});
	}

	@Test
	void attention_searchesNameAndId() {
		console(operation -> {
		}, fixture -> assertThat(fixture.service().attention(0, 50, "UMBRELLA", null, null)
				.map(TenantAttention::getTenantId)
				.toList()).containsExactly("umbrella"));
	}

	@Test
	void attention_findsThePositionOfARow() {
		console(operation -> {
		}, fixture -> {
			List<TenantAttention> rows = fixture.service().attention(0, 50, null, null, null).toList();

			assertThat(fixture.service().attentionPositionOf(rows.get(0), null, null, null)).isZero();
			assertThat(fixture.service().attentionPositionOf(rows.get(3), null, null, null)).isEqualTo(3);
			// Under the suspended chip the list is globex, umbrella, zeta: umbrella is the second row.
			assertThat(fixture.service().attentionPositionOf(rows.get(3), null,
					TenantConsoleFilter.status(TenantStatus.SUSPENDED), null)).isEqualTo(1);
			assertThat(fixture.service().attentionPositionOf(null, null, null, null)).isNull();
		});
	}

	@Test
	void attention_refusesASortAndAFilterItDoesNotDeclare() {
		console(operation -> {
		}, fixture -> {
			QueryFilter foreign = new QueryFilter() {

				private static final long serialVersionUID = 1L;

				@Override
				public void validate() {
				}
			};

			assertThatThrownBy(() -> fixture.service().attention(0, 10, null, foreign, null))
					.isInstanceOf(IllegalArgumentException.class)
					.hasMessageContaining("accepts only");
			assertThatThrownBy(() -> fixture.service().attention(0, 10, null, null,
					QuerySort.asc(PathProperty.create("name", String.class))))
					.isInstanceOf(IllegalArgumentException.class)
					.hasMessageContaining("does not sort");
			assertThatThrownBy(() -> fixture.service().attention(-1, 10, null, null, null))
					.isInstanceOf(IllegalArgumentException.class);
			assertThatThrownBy(() -> fixture.service().attention(0, 0, null, null, null))
					.isInstanceOf(IllegalArgumentException.class);
		});
	}

	@Test
	void attention_asksTheAuthorizerFirst() {
		console(operation -> {
			throw new SecurityException("denied: " + operation);
		}, fixture -> {
			assertThatThrownBy(() -> fixture.service().attention(0, 10, null, null, null))
					.isInstanceOf(SecurityException.class);
			assertThatThrownBy(() -> fixture.service().attentionCount(null)).isInstanceOf(SecurityException.class);
		});
	}

	// ── retention and tombstones ──────────────────────────────────────────────────────────

	@Test
	void retention_listsTheTombstonedTenantsOnly() {
		console(operation -> {
		}, fixture -> {
			List<String> ids = fixture.service().retention(0, 50, null, null, null)
					.map(TenantRetention::getTenantId)
					.toList();

			// Only the tenant whose record is marked as a tombstone: a suspended or provisioning
			// tenant is not on a retention clock.
			assertThat(ids).containsExactly("soylent");
			assertThat(fixture.service().retentionCount(null)).isEqualTo(1);
		});
	}

	@Test
	void retention_readsWhatTheRecordSaysAboutTheData() {
		console(operation -> {
		}, fixture -> {
			TenantRetention row = fixture.service().retention(0, 50, null, null, null).findFirst().orElseThrow();

			assertThat(row.getTenant()).isEqualTo("Soylent Corp");
			assertThat(row.getTerminatedAt()).isEqualTo("2099-01-31 23:00 UTC");
			assertThat(row.getPurgeAfter()).isEqualTo("2099-03-01 00:00 UTC");
			assertThat(row.getDisposition()).isEqualTo("Delete");
			assertThat(row.state()).isEqualTo(TenantRetention.State.RETENTION_RUNNING);
			assertThat(row.getSummary()).isEqualTo("Kept until 2099-03-01 00:00 UTC (30 days, delete).");
		});
	}

	@Test
	void retention_narrowsWithTheChipsAndSearches() {
		console(operation -> {
		}, fixture -> {
			assertThat(fixture.service()
					.retention(0, 50, null, TenantConsoleFilter.status(TenantStatus.DELETED), null)
					.map(TenantRetention::getTenantId)
					.toList()).containsExactly("soylent");
			assertThat(fixture.service()
					.retention(0, 50, null, TenantConsoleFilter.status(TenantStatus.ACTIVE), null)
					.map(TenantRetention::getTenantId)
					.toList()).isEmpty();
			assertThat(fixture.service().retentionCount(TenantConsoleFilter.plan(TenantPlan.FREE))).isEqualTo(1);
			assertThat(fixture.service().retentionCount(TenantConsoleFilter.plan(TenantPlan.ENTERPRISE))).isZero();
			assertThat(fixture.service().retention(0, 50, "SOYLENT", null, null)
					.map(TenantRetention::getTenantId)
					.toList()).containsExactly("soylent");
			assertThat(fixture.service().retention(0, 50, "acme", null, null)
					.map(TenantRetention::getTenantId)
					.toList()).isEmpty();
		});
	}

	@Test
	void retention_findsThePositionOfARow() {
		console(operation -> {
		}, fixture -> {
			TenantRetention row = fixture.service().retention(0, 50, null, null, null).findFirst().orElseThrow();

			assertThat(fixture.service().retentionPositionOf(row, null, null, null)).isZero();
			assertThat(fixture.service().retentionPositionOf(null, null, null, null)).isNull();
		});
	}

	@Test
	void retention_refusesASortAndAFilterItDoesNotDeclare() {
		console(operation -> {
		}, fixture -> {
			QueryFilter foreign = new QueryFilter() {

				private static final long serialVersionUID = 1L;

				@Override
				public void validate() {
				}
			};

			assertThatThrownBy(() -> fixture.service().retention(0, 10, null, foreign, null))
					.isInstanceOf(IllegalArgumentException.class)
					.hasMessageContaining("accepts only");
			assertThatThrownBy(() -> fixture.service().retention(0, 10, null, null,
					QuerySort.asc(PathProperty.create("name", String.class))))
					.isInstanceOf(IllegalArgumentException.class)
					.hasMessageContaining("does not sort");
			assertThatThrownBy(() -> fixture.service().retention(-1, 10, null, null, null))
					.isInstanceOf(IllegalArgumentException.class);
			assertThatThrownBy(() -> fixture.service().retention(0, 0, null, null, null))
					.isInstanceOf(IllegalArgumentException.class);
		});
	}

	@Test
	void retention_asksTheAuthorizerFirst() {
		console(operation -> {
			throw new SecurityException("denied: " + operation);
		}, fixture -> {
			assertThatThrownBy(() -> fixture.service().retention(0, 10, null, null, null))
					.isInstanceOf(SecurityException.class);
			assertThatThrownBy(() -> fixture.service().retentionCount(null)).isInstanceOf(SecurityException.class);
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
		public Optional<InvoiceSummary> invoice(String tenantId, String invoiceId) {
			asked.add("invoice:" + tenantId + ":" + invoiceId);
			return Optional.of(new InvoiceSummary(invoiceId, tenantId, new BigDecimal("49.00"), "EUR", "OPEN",
					Instant.parse("2026-01-01T00:00:00Z"), null, "ext-1"));
		}

		@Override
		public SubscriptionSummary cancel(String tenantId) {
			asked.add("cancel:" + tenantId);
			return new SubscriptionSummary(tenantId, TenantPlan.PROFESSIONAL, "CANCELLED", null, null, null,
					Instant.parse("2026-02-01T00:00:00Z"));
		}
	}

	// ── quotas and usage ─────────────────────────────────────────────────────────────────

	@Test
	void quotas_readWhatTheModuleReportsForTheTenantItIsAskedFor() {
		RecordingQuota quota = new RecordingQuota();
		console(operation -> {
		}, null, null, quota, fixture -> {
			when(fixture.admin().findById("acme")).thenReturn(Optional.of(
					tenant("acme", "Acme Corporation", TenantPlan.PROFESSIONAL, TenantStatus.ACTIVE)));

			assertThat(fixture.service().quotasSupported()).isTrue();
			assertThat(fixture.service().quotas("acme")).singleElement()
					.satisfies(row -> assertThat(row.getState()).isEqualTo(QuotaSummary.State.WITHIN_LIMIT));
			// The call names the tenant the console was asked about: a quota is evaluated against the
			// bound tenant's plan, and a usage provider may read that tenant's own schema.
			assertThat(quota.asked).containsExactly("quotas:acme");
		});
	}

	@Test
	void quotas_areAbsentWhenTheModuleIsMissing() {
		console(operation -> {
		}, fixture -> {
			assertThat(fixture.service().quotasSupported()).isFalse();
			assertThatThrownBy(() -> fixture.service().quotas("acme")).isInstanceOf(IllegalStateException.class);
		});
	}

	@Test
	void quotas_askTheAuthorizerFirst() {
		RecordingQuota quota = new RecordingQuota();
		console(operation -> {
			throw new SecurityException("denied: " + operation);
		}, null, null, quota, fixture -> {
			assertThatThrownBy(() -> fixture.service().quotas("acme")).isInstanceOf(SecurityException.class);
			assertThat(quota.asked).isEmpty();
		});
	}

	@Test
	void quotas_refuseATenantThatNoLongerExists() {
		RecordingQuota quota = new RecordingQuota();
		console(operation -> {
		}, null, null, quota, fixture -> {
			assertThatThrownBy(() -> fixture.service().quotas("ghost")).isInstanceOf(IllegalArgumentException.class);
			assertThat(quota.asked).isEmpty();
		});
	}

	/** A quota module that records what it was asked, so the console's translation can be checked. */
	private static final class RecordingQuota implements QuotaSupport {

		private final List<String> asked = new ArrayList<>();

		@Override
		public boolean available() {
			return true;
		}

		@Override
		public List<QuotaSummary> quotas(String tenantId) {
			asked.add("quotas:" + tenantId);
			return List.of(QuotaSummary.of("max_users", "Maximum number of active users", 3, 10, false, false));
		}
	}

	@Test
	void billing_readsOneInvoiceOfTheTenantItIsAskedFor() {
		RecordingBilling billing = new RecordingBilling();
		console(operation -> {
		}, null, billing, fixture -> {
			when(fixture.admin().findById("acme")).thenReturn(Optional.of(
					tenant("acme", "Acme Corporation", TenantPlan.PROFESSIONAL, TenantStatus.ACTIVE)));

			assertThat(fixture.service().invoice("acme", "inv-1")).get()
					.extracting(InvoiceSummary::invoiceId).isEqualTo("inv-1");

			assertThat(billing.asked).containsExactly("invoice:acme:inv-1");
		});
	}

	// ── payment method, refunds and dunning ───────────────────────────────────────────────

	@Test
	void paymentOperationsAndDunning_areAbsentWhenThePortsAreMissing() {
		console(operation -> {
		}, fixture -> {
			assertThat(fixture.service().paymentOperationsSupported()).isFalse();
			assertThat(fixture.service().invoiceRefunds("acme", "inv-1")).isEmpty();
			assertThat(fixture.service().refundableAmount("acme", "inv-1")).isEmpty();
			assertThatThrownBy(() -> fixture.service().registerPaymentCustomer("acme"))
					.isInstanceOf(IllegalStateException.class);
			assertThatThrownBy(() -> fixture.service().attachPaymentMethod("acme",
					new PaymentMethodForm("tok_1", "CARD", "4242", 12, 2030)))
					.isInstanceOf(IllegalStateException.class);
			assertThatThrownBy(() -> fixture.service().refundInvoice("acme", "inv-1", new BigDecimal("10.00"),
					"duplicate charge", "key-1")).isInstanceOf(IllegalStateException.class);

			assertThat(fixture.service().dunningSupported()).isFalse();
			assertThat(fixture.service().dunning("acme")).isEmpty();
			assertThatThrownBy(() -> fixture.service().processDueDunning("acme"))
					.isInstanceOf(IllegalStateException.class);
		});
	}

	@Test
	void paymentOperations_readAndWriteThroughThePortOfTheTenantTheyAreAskedFor() {
		RecordingPayments payments = new RecordingPayments();
		console(operation -> {
		}, null, null, null, null, payments, null, fixture -> {
			// The provider customer is created with the registry's own name and admin email, which is
			// what a provider shows a human.
			when(fixture.admin().findById("acme")).thenReturn(Optional.of(withAttributes(
					tenant("acme", "Acme Corporation", TenantPlan.PROFESSIONAL, TenantStatus.ACTIVE),
					"adminEmail", "ops@acme.example")));

			assertThat(fixture.service().paymentOperationsSupported()).isTrue();
			assertThat(fixture.service().registerPaymentCustomer("acme").customerRef()).isEqualTo("sbx_cus_1");
			assertThat(fixture.service().attachPaymentMethod("acme",
					new PaymentMethodForm("tok_1", "CARD", "4242", 12, 2030)).getMethodLabel())
					.isEqualTo("Card •••• 4242");
			assertThat(fixture.service().invoiceRefunds("acme", "inv-1")).singleElement()
					.satisfies(refund -> assertThat(refund.isSettled()).isTrue());
			assertThat(fixture.service().refundableAmount("acme", "inv-1")).contains(new BigDecimal("39.00"));

			PaymentRefundSummary refund = fixture.service().refundInvoice("acme", "inv-1", new BigDecimal("10.00"),
					"duplicate charge", "key-1");

			assertThat(refund.refundId()).isEqualTo("RFD-inv-1-1");
			// Every call names the tenant the console was asked about: payment profiles and refunds
			// live in the tenant's own schema.
			assertThat(payments.asked).containsExactly("customer:acme:ops@acme.example", "attach:acme:tok_1:CARD",
					"refunds:acme:inv-1", "refundable:acme:inv-1", "refund:acme:inv-1:10.00:key-1:duplicate charge");
		});
	}

	@Test
	void paymentOperations_askTheAuthorizerFirst() {
		RecordingPayments payments = new RecordingPayments();
		console(operation -> {
			throw new SecurityException("denied: " + operation);
		}, null, null, null, null, payments, null, fixture -> {
			assertThatThrownBy(() -> fixture.service().registerPaymentCustomer("acme"))
					.isInstanceOf(SecurityException.class);
			assertThatThrownBy(() -> fixture.service().attachPaymentMethod("acme",
					new PaymentMethodForm("tok_1", "CARD", "4242", 12, 2030)))
					.isInstanceOf(SecurityException.class);
			assertThatThrownBy(() -> fixture.service().invoiceRefunds("acme", "inv-1"))
					.isInstanceOf(SecurityException.class);
			assertThatThrownBy(() -> fixture.service().refundableAmount("acme", "inv-1"))
					.isInstanceOf(SecurityException.class);
			assertThatThrownBy(() -> fixture.service().refundInvoice("acme", "inv-1", new BigDecimal("10.00"),
					"duplicate charge", "key-1")).isInstanceOf(SecurityException.class);
			assertThat(payments.asked).isEmpty();
		});
	}

	@Test
	void dunning_readsAndAdvancesTheCaseOfTheTenantItIsAskedFor() {
		RecordingDunning dunning = new RecordingDunning();
		console(operation -> {
		}, null, null, null, null, null, dunning, fixture -> {
			when(fixture.admin().findById("hooli")).thenReturn(Optional.of(
					tenant("hooli", "Hooli", TenantPlan.FREE, TenantStatus.SUSPENDED)));

			assertThat(fixture.service().dunningSupported()).isTrue();
			DunningSummary record = fixture.service().dunning("hooli").orElseThrow();
			assertThat(record.state()).isEqualTo("RETRYING");
			assertThat(record.isOpen()).isTrue();
			// The next retry is a day after the failure: due after it, not before it.
			assertThat(record.isDueAt(Instant.parse("2026-01-03T00:00:00Z"))).isTrue();
			assertThat(record.isDueAt(Instant.parse("2026-01-01T12:00:00Z"))).isFalse();

			assertThat(fixture.service().processDueDunning("hooli")).singleElement()
					.satisfies(advanced -> assertThat(advanced.attempts()).isEqualTo(2));
			assertThat(dunning.asked).containsExactly("dunning:hooli", "process:hooli");
		});
	}

	@Test
	void dunning_asksTheAuthorizerFirst() {
		RecordingDunning dunning = new RecordingDunning();
		console(operation -> {
			throw new SecurityException("denied: " + operation);
		}, null, null, null, null, null, dunning, fixture -> {
			assertThatThrownBy(() -> fixture.service().dunning("hooli")).isInstanceOf(SecurityException.class);
			assertThatThrownBy(() -> fixture.service().processDueDunning("hooli"))
					.isInstanceOf(SecurityException.class);
			assertThat(dunning.asked).isEmpty();
		});
	}

	/** A payment-operations port that records what it was asked, so the console's translation can be checked. */
	private static final class RecordingPayments implements PaymentOperationsSupport {

		private final List<String> asked = new ArrayList<>();

		@Override
		public boolean available() {
			return true;
		}

		@Override
		public PaymentProfileSummary registerCustomer(String tenantId, String email, String name) {
			asked.add("customer:" + tenantId + ":" + email);
			return new PaymentProfileSummary(tenantId, "sandbox", "sbx_cus_1", null, null, null, null, null,
					Instant.parse("2026-01-01T00:00:00Z"));
		}

		@Override
		public PaymentProfileSummary attachPaymentMethod(String tenantId, PaymentMethodForm form) {
			asked.add("attach:" + tenantId + ":" + form.token() + ":" + form.type());
			return new PaymentProfileSummary(tenantId, "sandbox", "sbx_cus_1", "sbx_pm_1", form.type(),
					form.last4(), form.expMonth(), form.expYear(), Instant.parse("2026-01-01T00:00:00Z"));
		}

		@Override
		public List<PaymentRefundSummary> refunds(String tenantId, String invoiceId) {
			asked.add("refunds:" + tenantId + ":" + invoiceId);
			return List.of(refund(tenantId, invoiceId));
		}

		@Override
		public Optional<BigDecimal> refundableAmount(String tenantId, String invoiceId) {
			asked.add("refundable:" + tenantId + ":" + invoiceId);
			return Optional.of(new BigDecimal("39.00"));
		}

		@Override
		public PaymentRefundSummary refund(String tenantId, String invoiceId, BigDecimal amount, String idempotencyKey,
				String reason) {
			asked.add("refund:" + tenantId + ":" + invoiceId + ":" + amount.toPlainString() + ":" + idempotencyKey
					+ ":" + reason);
			return refund(tenantId, invoiceId);
		}

		private static PaymentRefundSummary refund(String tenantId, String invoiceId) {
			return new PaymentRefundSummary("RFD-" + invoiceId + "-1", tenantId, invoiceId, 1, "sbx_ch_1", "sbx_re_1",
					new BigDecimal("10.00"), "USD", "SUCCEEDED", "duplicate charge", null,
					"Sandbox refund succeeded", Instant.parse("2026-01-02T00:00:00Z"),
					Instant.parse("2026-01-02T00:01:00Z"));
		}
	}

	/** A dunning port that records what it was asked, so the console's translation can be checked. */
	private static final class RecordingDunning implements DunningSupport {

		private final List<String> asked = new ArrayList<>();

		@Override
		public boolean available() {
			return true;
		}

		@Override
		public Optional<DunningSummary> dunning(String tenantId) {
			asked.add("dunning:" + tenantId);
			return Optional.of(new DunningSummary(tenantId, "inv-hooli-1", "RETRYING", 1,
					Instant.parse("2026-01-02T00:00:00Z"), null, Instant.parse("2026-01-01T00:00:00Z"),
					Instant.parse("2026-01-01T00:00:00Z"), null, null, "payment failed"));
		}

		@Override
		public List<DunningSummary> processDue(String tenantId) {
			asked.add("process:" + tenantId);
			return List.of(new DunningSummary(tenantId, "inv-hooli-1", "RETRYING", 2,
					Instant.parse("2026-01-05T00:00:00Z"), null, Instant.parse("2026-01-01T00:00:00Z"),
					Instant.parse("2026-01-03T00:00:00Z"), null, null, "DECLINED: card_declined"));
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
		console(authorizer, audit, billing, null, body);
	}

	private static void console(TenantConsoleAuthorizer authorizer, AuditSupport audit, BillingSupport billing,
			QuotaSupport quota, Consumer<Fixture> body) {
		console(authorizer, audit, billing, quota, null, null, null, body);
	}

	/** The same fixture, built with the optional ports the console can be given. */
	private static void console(TenantConsoleAuthorizer authorizer, AuditSupport audit, BillingSupport billing,
			QuotaSupport quota, UpgradeCheckoutSupport checkout, PaymentOperationsSupport payments,
			DunningSupport dunning, Consumer<Fixture> body) {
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
							.executeWithoutResult(status -> seed().forEach(entityManager::persist));

					TenantAdminService admin = mock(TenantAdminService.class);
					TenantOnboardingService onboarding = mock(TenantOnboardingService.class);
					TenantOffboardingService offboarding = mock(TenantOffboardingService.class);
					body.accept(new Fixture(new DefaultTenantConsoleService(entityManager, admin, onboarding, offboarding,
							new TenantLifecycleProperties(), authorizer, null, null, audit, billing, quota,
							JobRunRecorder.noop(), checkout, payments, dunning), admin, onboarding, offboarding));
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

	/** The same tenant with attributes recorded on it, as the platform's own services write them. */
	private static TenantDetails withAttributes(TenantDetails tenant, String... keysAndValues) {
		TenantDetails.Builder builder = tenant.toBuilder();
		for (int i = 0; i < keysAndValues.length; i += 2) {
			builder.attribute(keysAndValues[i], keysAndValues[i + 1]);
		}
		return builder.build();
	}

	@EntityScan("com.holonplatform.multitenant")
	static class EntityScanConfig {
	}
}

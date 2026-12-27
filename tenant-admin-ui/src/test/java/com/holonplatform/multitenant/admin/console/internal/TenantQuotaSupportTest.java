package com.holonplatform.multitenant.admin.console.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.admin.console.QuotaLimitSummary;
import com.holonplatform.multitenant.admin.console.QuotaSummary;
import com.holonplatform.multitenant.permissions.SystemPermissionContext;
import com.holonplatform.multitenant.quotas.QuotaDefinition;
import com.holonplatform.multitenant.quotas.QuotaKey;
import com.holonplatform.multitenant.quotas.QuotaKeys;
import com.holonplatform.multitenant.quotas.QuotaUsageProvider;
import com.holonplatform.multitenant.quotas.internal.DefaultTenantQuotaService;

import org.junit.jupiter.api.Test;

/**
 * The adapter between the quota module and the console's own records.
 *
 * <p>It runs against the platform's real quota service rather than a mock: what matters is that a
 * quota the platform refuses to evaluate - a plan with no configured limit, a provider that fails -
 * becomes a row an operator can read instead of an empty screen.
 */
class TenantQuotaSupportTest {

	private static final QuotaKey CONTACTS = key("max_contacts", "Maximum number of CRM contacts");

	@Test
	void quotas_areTranslatedIntoTheConsolesOwnRecordInKeyOrder() {
		DefaultTenantQuotaService service = service(usage(QuotaKeys.MAX_USERS, 12L));
		service.registerQuota(QuotaDefinition.builder(QuotaKeys.MAX_USERS)
				.limit(TenantPlan.FREE, 3).limit(TenantPlan.STARTER, 10).limit(TenantPlan.PROFESSIONAL, 50)
				.limit(TenantPlan.ENTERPRISE, -1).build());
		// Registered second, read first: the console declares key order, not registration order.
		service.registerQuota(QuotaDefinition.builder(CONTACTS).allPlans(1_000).build());

		List<QuotaSummary> rows = quotas(service, TenantPlan.PROFESSIONAL);

		assertThat(rows).extracting(QuotaSummary::getKey).containsExactly("max_contacts", "max_users");
		assertThat(rows.get(1).getUsage()).isEqualTo(12L);
		assertThat(rows.get(1).getLimit()).isEqualTo(50L);
		assertThat(rows.get(1).getState()).isEqualTo(QuotaSummary.State.WITHIN_LIMIT);
		assertThat(rows.get(1).getDetail()).isEqualTo("12 of 50 used; 38 left.");
	}

	@Test
	void aPlanWithNoConfiguredLimitIsReportedAndTheOthersAreStillRead() {
		DefaultTenantQuotaService service = service(usage(QuotaKeys.MAX_USERS, 1L));
		// Only the FREE plan is configured, and the tenant is on PROFESSIONAL.
		service.registerQuota(QuotaDefinition.builder(QuotaKeys.MAX_USERS).limit(TenantPlan.FREE, 3).build());
		service.registerQuota(QuotaDefinition.builder(CONTACTS).allPlans(1_000).build());

		List<QuotaSummary> rows = quotas(service, TenantPlan.PROFESSIONAL);

		// The platform's own getAllQuotas would have failed as a whole here; the console shows the
		// misconfigured quota next to the one that is fine.
		assertThat(rows).extracting(QuotaSummary::getState)
				.containsExactly(QuotaSummary.State.WITHIN_LIMIT, QuotaSummary.State.NOT_CONFIGURED);
		assertThat(rows.get(1).getDetail()).isEqualTo("No limit is configured for the PROFESSIONAL plan.");
	}

	@Test
	void aProviderThatFailsMakesTheQuotaUnreadable() {
		DefaultTenantQuotaService service = service(new QuotaUsageProvider() {

			@Override
			public boolean supports(QuotaKey key) {
				return QuotaKeys.MAX_USERS.key().equals(key.key());
			}

			@Override
			public long getCurrentUsage(String tenantId, QuotaKey key) {
				throw new IllegalStateException("the tenant schema is gone");
			}
		});
		service.registerQuota(QuotaDefinition.builder(QuotaKeys.MAX_USERS).allPlans(10).build());

		List<QuotaSummary> rows = quotas(service, TenantPlan.PROFESSIONAL);

		assertThat(rows).singleElement().satisfies(row -> {
			assertThat(row.getState()).isEqualTo(QuotaSummary.State.UNREADABLE);
			assertThat(row.getDetail()).isEqualTo("The quota could not be read: the tenant schema is gone");
		});
	}

	@Test
	void anUnlimitedPlanIsReportedAsUnlimited() {
		DefaultTenantQuotaService service = service(usage(QuotaKeys.MAX_USERS, 400L));
		service.registerQuota(QuotaDefinition.builder(QuotaKeys.MAX_USERS)
				.limit(TenantPlan.FREE, 3).limit(TenantPlan.STARTER, 10).limit(TenantPlan.PROFESSIONAL, 50)
				.limit(TenantPlan.ENTERPRISE, -1).build());

		List<QuotaSummary> rows = quotas(service, TenantPlan.ENTERPRISE);

		assertThat(rows).singleElement().satisfies(row -> {
			assertThat(row.getState()).isEqualTo(QuotaSummary.State.UNLIMITED);
			assertThat(row.getDetail()).isEqualTo("400 used; the plan sets no limit.");
		});
	}

	@Test
	void aQuotaWithNoProviderReadsZero() {
		// The platform assumes zero when no provider is registered for a key; the console reports
		// what the platform said rather than guessing otherwise.
		DefaultTenantQuotaService service = service();
		service.registerQuota(QuotaDefinition.builder(CONTACTS).allPlans(1_000).build());

		List<QuotaSummary> rows = quotas(service, TenantPlan.PROFESSIONAL);

		assertThat(rows).singleElement().satisfies(row -> {
			assertThat(row.getUsage()).isZero();
			assertThat(row.getState()).isEqualTo(QuotaSummary.State.WITHIN_LIMIT);
		});
	}

	@Test
	void aUsageProviderThatNeedsTheSystemScopeIsStillRead() {
		// The platform's own max_users provider counts through a permission-guarded service, and an
		// operator holds no tenant-bound permissions: without the system scope the row would always
		// come back unreadable instead of showing the count.
		DefaultTenantQuotaService service = service(new QuotaUsageProvider() {

			@Override
			public boolean supports(QuotaKey key) {
				return QuotaKeys.MAX_USERS.key().equals(key.key());
			}

			@Override
			public long getCurrentUsage(String tenantId, QuotaKey key) {
				if (!SystemPermissionContext.isSystemCall()) {
					throw new IllegalStateException("permission denied");
				}
				return 7L;
			}
		});
		service.registerQuota(QuotaDefinition.builder(QuotaKeys.MAX_USERS).allPlans(10).build());

		List<QuotaSummary> rows = quotas(service, TenantPlan.PROFESSIONAL);

		assertThat(rows).singleElement().satisfies(row -> {
			assertThat(row.getState()).isEqualTo(QuotaSummary.State.WITHIN_LIMIT);
			assertThat(row.getUsage()).isEqualTo(7L);
		});
		// The scope is entered for the check only: it must not outlive the call that needed it.
		assertThat(SystemPermissionContext.isSystemCall()).isFalse();
	}

	@Test
	void anAdapterWithoutItsServiceIsNotAvailable() {
		assertThat(new TenantQuotaSupport(null).available()).isFalse();
		assertThat(new TenantQuotaSupport(null).quotas("acme")).isEmpty();
		assertThat(new TenantQuotaSupport(service()).available()).isTrue();
	}

	// ── support ──────────────────────────────────────────────────────────────────────────

	/** The rows for a tenant on the given plan, read with that tenant bound as the platform requires. */
	private static List<QuotaSummary> quotas(DefaultTenantQuotaService service, TenantPlan plan) {
		return TenantContextTemplate.call(tenant(plan), () -> new TenantQuotaSupport(service).quotas("acme"));
	}

	private static DefaultTenantQuotaService service(QuotaUsageProvider... providers) {
		// The usage cache is off: a test must read the provider it just wrote, not a cached count.
		return new DefaultTenantQuotaService(List.of(providers), false, 1_000L);
	}

	private static QuotaUsageProvider usage(QuotaKey key, long value) {
		return new QuotaUsageProvider() {

			@Override
			public boolean supports(QuotaKey candidate) {
				return key.key().equals(candidate.key());
			}

			@Override
			public long getCurrentUsage(String tenantId, QuotaKey candidate) {
				return value;
			}
		};
	}

	private static QuotaKey key(String key, String description) {
		return new QuotaKey() {

			@Override
			public String key() {
				return key;
			}

			@Override
			public String description() {
				return description;
			}
		};
	}

	private static TenantDetails tenant(TenantPlan plan) {
		return TenantDetails.builder("acme").name("Acme Corporation").plan(plan).status(TenantStatus.ACTIVE).build();
	}

	@Test
	void theLimitsOfAPlanAreReadFromTheDefinitionsAndAGapIsReported() {
		DefaultTenantQuotaService service = service(usage(QuotaKeys.MAX_USERS, 12L));
		service.registerQuota(QuotaDefinition.builder(QuotaKeys.MAX_USERS)
				.limit(TenantPlan.FREE, 3).limit(TenantPlan.STARTER, 10).limit(TenantPlan.PROFESSIONAL, 50)
				.limit(TenantPlan.ENTERPRISE, -1).build());
		// Configured for the two smallest plans only: the larger plans get a quota the platform
		// refuses to evaluate, and the upgrade preview has to say that before anything is switched.
		service.registerQuota(QuotaDefinition.builder(CONTACTS)
				.limit(TenantPlan.FREE, 500).limit(TenantPlan.STARTER, 5_000).build());

		List<QuotaLimitSummary> professional = new TenantQuotaSupport(service).limits(TenantPlan.PROFESSIONAL);

		assertThat(professional).extracting(QuotaLimitSummary::getKey).containsExactly("max_contacts", "max_users");
		assertThat(professional.get(0).isConfigured()).isFalse();
		assertThat(professional.get(0).getLimitText()).isEqualTo("Not configured for this plan");
		assertThat(professional.get(1).getLimit()).isEqualTo(50L);
		assertThat(professional.get(1).getLimitText()).isEqualTo("50");

		List<QuotaLimitSummary> enterprise = new TenantQuotaSupport(service).limits(TenantPlan.ENTERPRISE);
		assertThat(enterprise.get(1).isUnlimited()).isTrue();
		assertThat(enterprise.get(1).getLimitText()).isEqualTo("Unlimited");
	}
}

package com.holonplatform.multitenant.harness;

import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.quotas.QuotaDefinition;
import com.holonplatform.multitenant.quotas.QuotaKeys;
import com.holonplatform.multitenant.quotas.TenantQuotaService;

import jakarta.annotation.PostConstruct;

import org.springframework.stereotype.Component;

/**
 * The quotas this harness pretends an application registered.
 *
 * <p>The quota module keeps its definitions in memory, so the console's quotas tab has nothing to
 * show until something registers them. {@code max_users} is left to the module's own provider,
 * which counts the tenant's users; the other keys are answered from the fixed numbers in
 * {@link HarnessQuotaConfiguration}.
 *
 * <p>Two definitions are deliberately imperfect, because the console has to show what the platform
 * says about them: one has no usage provider at all, and one configures no limit for the two larger
 * plans - which the platform refuses to evaluate.
 *
 * <p>Registered in {@code @PostConstruct} rather than by a configuration class that injects the
 * service: the service is built from the usage provider beans, so a class that both injects it and
 * declares one of them is a bean cycle.
 */
@Component
public class HarnessQuotaDefinitions {

	private final TenantQuotaService quotas;

	public HarnessQuotaDefinitions(TenantQuotaService quotas) {
		this.quotas = quotas;
	}

	@PostConstruct
	void registerQuotas() {
		quotas.registerQuota(QuotaDefinition.builder(QuotaKeys.MAX_USERS)
				.limit(TenantPlan.FREE, 3).limit(TenantPlan.STARTER, 10)
				.limit(TenantPlan.PROFESSIONAL, 50).limit(TenantPlan.ENTERPRISE, -1).build());
		quotas.registerQuota(QuotaDefinition.builder(QuotaKeys.MAX_CONTACTS)
				.limit(TenantPlan.FREE, 500).limit(TenantPlan.STARTER, 5_000)
				.limit(TenantPlan.PROFESSIONAL, 50_000).limit(TenantPlan.ENTERPRISE, -1).build());
		quotas.registerQuota(QuotaDefinition.builder(QuotaKeys.MAX_STORAGE_MB)
				.limit(TenantPlan.FREE, 1_024).limit(TenantPlan.STARTER, 10_240)
				.limit(TenantPlan.PROFESSIONAL, 102_400).limit(TenantPlan.ENTERPRISE, -1).build());
		quotas.registerQuota(QuotaDefinition.builder(QuotaKeys.MAX_API_KEYS)
				.limit(TenantPlan.FREE, 2).limit(TenantPlan.STARTER, 10)
				.limit(TenantPlan.PROFESSIONAL, 50).limit(TenantPlan.ENTERPRISE, -1).build());
		// No usage provider answers this key: the platform reports zero, and the console says what
		// the platform said rather than guessing otherwise.
		quotas.registerQuota(QuotaDefinition.builder(QuotaKeys.MAX_WEBHOOKS)
				.limit(TenantPlan.FREE, 1).limit(TenantPlan.STARTER, 5)
				.limit(TenantPlan.PROFESSIONAL, 25).limit(TenantPlan.ENTERPRISE, -1).build());
		// Configured for the two smallest plans only: a PROFESSIONAL or ENTERPRISE tenant gets a
		// quota the platform's default policy refuses to evaluate.
		quotas.registerQuota(QuotaDefinition.builder(QuotaKeys.MAX_CUSTOM_FIELDS)
				.limit(TenantPlan.FREE, 5).limit(TenantPlan.STARTER, 20).build());
	}
}

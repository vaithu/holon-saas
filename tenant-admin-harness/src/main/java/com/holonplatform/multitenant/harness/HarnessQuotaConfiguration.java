package com.holonplatform.multitenant.harness;

import java.util.Map;

import com.holonplatform.multitenant.quotas.QuotaKey;
import com.holonplatform.multitenant.quotas.QuotaUsageProvider;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The usage the quota module reads for the keys no real provider counts.
 *
 * <p>This class declares a bean and nothing else, on purpose: the quota service is built from
 * every {@link QuotaUsageProvider} bean in the context, so a configuration class that both declares
 * one and injects {@code TenantQuotaService} would be a bean cycle - the service cannot exist
 * before the provider it is built from. The quota definitions live in
 * {@link HarnessQuotaDefinitions}, which declares no beans.
 */
@Configuration
public class HarnessQuotaConfiguration {

	/** Fixed development usage for the keys no real provider counts. */
	@Bean
	public QuotaUsageProvider harnessQuotaUsageProvider() {
		Map<String, Map<String, Long>> usage = Map.of(
				"acme", Map.of("max_contacts", 12_480L, "max_storage_mb", 4_096L, "max_api_keys", 7L),
				"aperture", Map.of("max_contacts", 480L, "max_storage_mb", 900L, "max_api_keys", 2L),
				"globex", Map.of("max_contacts", 250_000L, "max_storage_mb", 512_000L, "max_api_keys", 40L),
				"initech", Map.of("max_contacts", 5_000L, "max_storage_mb", 10_240L, "max_api_keys", 4L),
				"piedpiper", Map.of("max_contacts", 31_200L, "max_storage_mb", 20_480L, "max_api_keys", 9L));
		return new QuotaUsageProvider() {

			@Override
			public boolean supports(QuotaKey key) {
				return usage.values().stream().anyMatch(keys -> keys.containsKey(key.key()));
			}

			@Override
			public long getCurrentUsage(String tenantId, QuotaKey key) {
				return usage.getOrDefault(tenantId, Map.of()).getOrDefault(key.key(), 0L);
			}
		};
	}
}

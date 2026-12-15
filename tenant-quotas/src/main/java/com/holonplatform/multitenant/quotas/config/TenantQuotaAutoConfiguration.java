package com.holonplatform.multitenant.quotas.config;

import com.holonplatform.multitenant.quotas.QuotaEnforcementPolicy;
import com.holonplatform.multitenant.quotas.QuotaUsageProvider;
import com.holonplatform.multitenant.quotas.TenantQuotaService;
import com.holonplatform.multitenant.quotas.internal.DefaultTenantQuotaService;
import com.holonplatform.multitenant.quotas.internal.QuotaAspect;
import com.holonplatform.multitenant.quotas.internal.UserCountQuotaProvider;
import com.holonplatform.multitenant.users.TenantUserService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

import java.util.List;

/**
 * Spring Boot auto-configuration for the tenant quota subsystem.
 *
 * <h2>What is registered</h2>
 * <ul>
 *   <li>A {@link DefaultTenantQuotaService} wiring all discovered {@link QuotaUsageProvider} beans.</li>
 *   <li>A {@link UserCountQuotaProvider} for the built-in {@code max_users} quota.</li>
 *   <li>A {@link QuotaAspect} for {@code @EnforceQuota} (when AspectJ is present).</li>
 * </ul>
 *
 * <h2>Registering quota definitions</h2>
 * <pre>{@code
 * @Autowired TenantQuotaService quotaService;
 *
 * @PostConstruct
 * void setupQuotas() {
 *     quotaService.registerQuota(QuotaDefinition.builder(QuotaKeys.MAX_USERS)
 *         .limit(TenantPlan.FREE, 3).limit(TenantPlan.STARTER, 10)
 *         .limit(TenantPlan.PROFESSIONAL, 50).limit(TenantPlan.ENTERPRISE, -1)
 *         .build());
 *
 *     quotaService.registerQuota(QuotaDefinition.builder(QuotaKeys.MAX_CONTACTS)
 *         .limit(TenantPlan.FREE, 500).limit(TenantPlan.STARTER, 5_000)
 *         .limit(TenantPlan.PROFESSIONAL, 50_000).limit(TenantPlan.ENTERPRISE, -1)
 *         .build());
 * }
 * }</pre>
 *
 * <h2>Fail-closed enforcement</h2>
 * <p>A quota check that cannot be answered is a configuration error, not a licence to skip
 * enforcement. Each of the three ambiguous cases can be relaxed independently:
 * <table>
 *   <caption>Properties</caption>
 *   <tr><th>Property</th><th>Default</th><th>Meaning when {@code false}</th></tr>
 *   <tr><td>{@code holon.tenant.quotas.fail-on-unknown-definition}</td><td>{@code true}</td>
 *       <td>an unregistered quota key is treated as unlimited</td></tr>
 *   <tr><td>{@code holon.tenant.quotas.fail-on-missing-plan-limit}</td><td>{@code true}</td>
 *       <td>a plan with no configured limit is treated as unlimited</td></tr>
 *   <tr><td>{@code holon.tenant.quotas.fail-on-missing-tenant}</td><td>{@code true}</td>
 *       <td>a check with no tenant bound is treated as unlimited (and
 *       {@code @EnforceQuota} is bypassed)</td></tr>
 * </table>
 *
 * <h2>Providing custom usage counts</h2>
 * <pre>{@code
 * @Component
 * public class ContactCountProvider implements QuotaUsageProvider {
 *     @Autowired ContactRepository repo;
 *     @Override public boolean supports(QuotaKey key) {
 *         return QuotaKeys.MAX_CONTACTS.key().equals(key.key());
 *     }
 *     @Override public long getCurrentUsage(String tenantId, QuotaKey key) {
 *         return repo.countByTenantId(tenantId);
 *     }
 * }
 * }</pre>
 */
@AutoConfiguration
public class TenantQuotaAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(UserCountQuotaProvider.class)
    public UserCountQuotaProvider userCountQuotaProvider(TenantUserService tenantUserService) {
        return new UserCountQuotaProvider(tenantUserService);
    }

    /**
     * The enforcement policy, built from the three {@code holon.tenant.quotas.*} properties.
     * All three default to {@code true} (fail closed) — see the class Javadoc.
     */
    @Bean
    @ConditionalOnMissingBean(QuotaEnforcementPolicy.class)
    public QuotaEnforcementPolicy quotaEnforcementPolicy(
            @Value("${holon.tenant.quotas.fail-on-unknown-definition:true}")
            boolean failOnUnknownDefinition,
            @Value("${holon.tenant.quotas.fail-on-missing-plan-limit:true}")
            boolean failOnMissingPlanLimit,
            @Value("${holon.tenant.quotas.fail-on-missing-tenant:true}")
            boolean failOnMissingTenant) {
        return new QuotaEnforcementPolicy(failOnUnknownDefinition, failOnMissingPlanLimit,
                failOnMissingTenant);
    }

    @Bean
    @ConditionalOnMissingBean(TenantQuotaService.class)
    public DefaultTenantQuotaService tenantQuotaService(
            @Autowired(required = false) List<QuotaUsageProvider> usageProviders,
            ObjectProvider<QuotaEnforcementPolicy> policy) {
        return new DefaultTenantQuotaService(usageProviders, true,
                DefaultTenantQuotaService.DEFAULT_CACHE_TTL_MS,
                policy.getIfAvailable(QuotaEnforcementPolicy::strict));
    }

    @Bean
    @ConditionalOnMissingBean(QuotaAspect.class)
    @ConditionalOnClass(name = "org.aspectj.lang.annotation.Aspect")
    public QuotaAspect quotaAspect(TenantQuotaService tenantQuotaService,
                                   ObjectProvider<QuotaEnforcementPolicy> policy) {
        return new QuotaAspect(tenantQuotaService,
                policy.getIfAvailable(QuotaEnforcementPolicy::strict));
    }
}


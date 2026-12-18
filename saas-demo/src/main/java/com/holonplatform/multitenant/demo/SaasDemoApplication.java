package com.holonplatform.multitenant.demo;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

import com.holonplatform.multitenant.demo.account.PlatformAccountRepository;
import com.vaadin.flow.component.page.AppShellConfigurator;

/**
 * Runnable demonstration of the holon-saas framework on H2 with one schema per tenant.
 *
 * <p>The demo walks through the full SaaS lifecycle:
 * <ol>
 *   <li>self-service tenant sign-up, which provisions a dedicated {@code tenant_<id>} schema</li>
 *   <li>tenant login (workspace + email + password)</li>
 *   <li>the owner inviting other users</li>
 *   <li>invitees accepting their invitation and choosing a password</li>
 *   <li>invitees signing in</li>
 *   <li>view-level authorization — each job role reaches only its own view</li>
 *   <li>method-level authorization — {@code @RequiresPermission} on the service layer</li>
 * </ol>
 *
 * <p>{@code @EntityScan} covers {@code com.holonplatform.multitenant} so Hibernate sees the
 * framework's own entities ({@code TenantDetails}, {@code TenantUser}, {@code UserInvitation},
 * the permission entities); several modules additionally contribute their packages through
 * their own entity-scan registrars.
 *
 * <p>{@code @EnableJpaRepositories} is declared explicitly, and scoped to this application, for
 * {@link PlatformAccountRepository}: the demo depends on {@code spring-data-jpa} rather than on
 * Boot's Data JPA starter, so no repository auto-configuration is on the classpath and the
 * repository interface would otherwise contribute no bean. The framework's own repositories are
 * deliberately not picked up here — they live outside this application's package and are created
 * by their modules through {@code HolonSaasRepositoryFactory}.
 */
@SpringBootApplication
@EntityScan("com.holonplatform.multitenant")
@EnableJpaRepositories(basePackageClasses = PlatformAccountRepository.class)
public class SaasDemoApplication implements AppShellConfigurator {

    public static void main(String[] args) {
        SpringApplication.run(SaasDemoApplication.class, args);
    }
}

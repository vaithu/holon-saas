package com.holonplatform.multitenant.admin.console.internal;

import com.holonplatform.multitenant.admin.console.TenantConsoleOperatorAccountService;
import com.holonplatform.multitenant.admin.console.TenantConsoleProperties;
import com.holonplatform.multitenant.admin.console.TenantConsoleSignInService;
import com.vaadin.flow.spring.security.VaadinSecurityConfigurer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;

/**
 * The console's own operator sign-in, off unless the application asks for it.
 *
 * <p>It is opt-in because an application that authenticates operators its own way - SSO, a gateway
 * in front of the console, its own login view - must not find a second sign-in screen on its
 * classpath, and because authentication is the one part of a console an application is most likely
 * to already own.
 *
 * <h2>What it adds</h2>
 * <ul>
 *   <li>an operator account source: the application's {@code UserDetailsService}, unless the
 *       application declares a {@link TenantConsoleOperatorAccountService} of its own;</li>
 *   <li>the {@link TenantConsoleSignInService} that verifies a password and establishes the
 *       session;</li>
 *   <li>the sign-in and sign-out routes, registered outside the application's layout;</li>
 *   <li>a {@code SecurityFilterChain} that requires an authenticated caller - only when the
 *       application declares none, because an application's own chain always wins.</li>
 * </ul>
 *
 * <h2>What it does not decide</h2>
 * <p>Authorization stays where it was: a signed-in caller who may not administer tenants is refused
 * by the console authorizer and the platform's {@code TenantAdminAuthorizer}, exactly as before.
 * The chain this class contributes authenticates; it never authorizes the console.
 */
@AutoConfiguration(after = TenantConsoleAutoConfiguration.class)
@ConditionalOnClass({ SecurityFilterChain.class, HttpSecurity.class, PasswordEncoder.class,
		UserDetailsService.class, VaadinSecurityConfigurer.class })
@ConditionalOnProperty(prefix = "holon.tenant.console", name = "sign-in-enabled", havingValue = "true")
@EnableConfigurationProperties(TenantConsoleProperties.class)
public class TenantConsoleSignInAutoConfiguration {

	private static final Logger log = LoggerFactory.getLogger(TenantConsoleSignInAutoConfiguration.class);

	/**
	 * The operator account source. Refuses to start rather than silently signing nobody in: a
	 * console whose sign-in accepts no credentials would look like a working sign-in.
	 */
	@Bean
	@ConditionalOnMissingBean(TenantConsoleOperatorAccountService.class)
	public TenantConsoleOperatorAccountService springUserDetailsOperatorAccountService(
			ObjectProvider<UserDetailsService> userDetailsService) {
		UserDetailsService service = userDetailsService.getIfAvailable();
		if (service == null) {
			throw new IllegalStateException("holon.tenant.console.sign-in-enabled=true needs to know where operator "
					+ "accounts live: declare a TenantConsoleOperatorAccountService bean, or a Spring Security "
					+ "UserDetailsService bean the console can adapt.");
		}
		log.info("Tenant console sign-in reads operator accounts from the application's UserDetailsService.");
		return new SpringUserDetailsOperatorAccountService(service);
	}

	@Bean
	@ConditionalOnMissingBean(SecurityContextRepository.class)
	public SecurityContextRepository tenantConsoleSecurityContextRepository() {
		return new HttpSessionSecurityContextRepository();
	}

	@Bean
	@ConditionalOnMissingBean(TenantConsoleSignInService.class)
	public TenantConsoleSignInService tenantConsoleSignInService(TenantConsoleOperatorAccountService accounts,
			ObjectProvider<PasswordEncoder> passwordEncoder, SecurityContextRepository securityContextRepository) {
		PasswordEncoder encoder = passwordEncoder.getIfAvailable();
		if (encoder == null) {
			throw new IllegalStateException("holon.tenant.console.sign-in-enabled=true needs a PasswordEncoder bean: "
					+ "the console verifies an operator's password against the encoded password of the account.");
		}
		return new DefaultTenantConsoleSignInService(accounts, encoder, securityContextRepository);
	}

	/**
	 * The chain an application gets when it declares none of its own.
	 *
	 * <p>It authenticates every request and nothing else: which requests a signed-in caller may
	 * make is decided by the console authorizer and by the application's own rules, and a library
	 * that quietly authorized paths would take that decision away. An application that needs
	 * anything else - public pages, its own login view, a different session policy - declares its
	 * own {@code SecurityFilterChain}, and this one is not created at all.
	 */
	@Bean
	@ConditionalOnMissingBean(SecurityFilterChain.class)
	public SecurityFilterChain tenantConsoleSecurityFilterChain(HttpSecurity http, TenantConsoleProperties properties)
			throws Exception {
		String signIn = ConsoleRoutes.normalize(properties.getSignInPath());
		log.info("No SecurityFilterChain bean found: the tenant console requires an authenticated caller, and signs "
				+ "operators in at '{}'.", signIn);
		// Vaadin's configurer is what keeps the framework's own requests and the sign-in page
		// reachable, so the default rule is declared through it rather than through
		// authorizeHttpRequests: Spring Security refuses any matcher configured after anyRequest.
		// The login view is named by path, not by class: the console registers its routes at service
		// init precisely so that no view carries a @Route annotation, and the overloads that take a
		// class refuse a view without one.
		//
		// Navigation access control is switched off on purpose. It answers from security annotations,
		// and the console carries none: it authorizes through its own authorizer, and the layout its
		// views are routed into belongs to the application. Left on, it denies every console screen in
		// an application whose layout has no annotation - a refusal this module has no business
		// imposing. An application that wants annotation-driven access control declares its own chain.
		http.with(VaadinSecurityConfigurer.vaadin(),
				configurer -> configurer.loginView(signIn).enableNavigationAccessControl(false)
						.anyRequest(requests -> requests.authenticated()));
		// Spring Security's own logout endpoint stays available and ends at the sign-in page; the
		// console's sign-out view needs no rule of its own, because a caller reaching it is signed in.
		http.logout(logout -> logout.logoutSuccessUrl("/" + signIn));
		return http.build();
	}

	@Bean
	@ConditionalOnMissingBean(TenantConsoleSignInRouteRegistrar.class)
	public TenantConsoleSignInRouteRegistrar tenantConsoleSignInRouteRegistrar(TenantConsoleProperties properties) {
		return new TenantConsoleSignInRouteRegistrar(properties);
	}
}

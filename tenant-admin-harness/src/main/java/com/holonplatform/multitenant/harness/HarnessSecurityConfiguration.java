package com.holonplatform.multitenant.harness;

import com.vaadin.flow.spring.security.VaadinSecurityConfigurer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

/**
 * The harness's security: enough to exercise the console's own operator sign-in, and nothing more.
 *
 * <p>The two accounts exist so that both halves of the console's rule can be seen: an operator, who
 * may administer tenants, and a member, who may sign in but may not. They are fixed credentials in
 * a development application that is never published; a deployment keeps operator accounts wherever
 * it keeps its own, and the console reads them from there.
 *
 * <p>The filter chain below is the harness's, not the module's: it is declared only while the
 * console's sign-in is off, because Spring Boot would otherwise install a default chain that
 * demands a login nobody can pass. With the console's sign-in on, the module contributes the chain
 * and this one backs off.
 */
@Configuration
public class HarnessSecurityConfiguration {

	private static final Logger log = LoggerFactory.getLogger(HarnessSecurityConfiguration.class);

	/** The operator the console's sign-in accepts: holds the platform's tenant administration role. */
	public static final String OPERATOR = "operator@holon.test";

	/** The operator password. Fixed, because this is a development harness. */
	public static final String OPERATOR_PASSWORD = "operator-secret";

	/** A caller who may sign in but may not administer tenants. */
	public static final String MEMBER = "member@holon.test";

	/** The member password. */
	public static final String MEMBER_PASSWORD = "member-secret";

	@Bean
	public PasswordEncoder passwordEncoder() {
		return new BCryptPasswordEncoder();
	}

	/**
	 * The account source the console's sign-in adapts when the application declares no
	 * {@code TenantConsoleOperatorAccountService} of its own.
	 */
	@Bean
	public UserDetailsService userDetailsService(PasswordEncoder passwordEncoder) {
		log.warn("This harness signs operators in with fixed in-memory credentials: {} / {} (operator) and {} / {} "
				+ "(member, refused by the console).", OPERATOR, OPERATOR_PASSWORD, MEMBER, MEMBER_PASSWORD);
		UserDetails operator = User.withUsername(OPERATOR).password(passwordEncoder.encode(OPERATOR_PASSWORD))
				.roles("PLATFORM_ADMIN").build();
		UserDetails member = User.withUsername(MEMBER).password(passwordEncoder.encode(MEMBER_PASSWORD))
				.roles("MEMBER").build();
		return new InMemoryUserDetailsManager(operator, member);
	}

	/**
	 * Keeps the harness open while the console's sign-in is off. Navigation access control is left
	 * off as well: the console's screens carry no Vaadin security annotation because the console
	 * authorizes through its own authorizer, and this chain must not turn that into a refusal.
	 */
	@Bean
	@ConditionalOnProperty(prefix = "holon.tenant.console", name = "sign-in-enabled", havingValue = "false",
			matchIfMissing = true)
	public SecurityFilterChain openHarnessSecurityFilterChain(HttpSecurity http) throws Exception {
		// The default rule goes through Vaadin's configurer, which also keeps the framework's own
		// requests reachable; Spring Security refuses any matcher configured after anyRequest.
		http.with(VaadinSecurityConfigurer.vaadin(),
				configurer -> configurer.enableNavigationAccessControl(false)
						.anyRequest(requests -> requests.permitAll()));
		return http.build();
	}
}

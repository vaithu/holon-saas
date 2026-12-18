package com.holonplatform.multitenant.demo.config;

import java.util.Objects;

import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.stereotype.Component;

import com.holonplatform.multitenant.security.TenantAwareUserDetails;
import com.holonplatform.multitenant.users.EmailVerificationEnforcer;
import com.vaadin.flow.server.VaadinServletRequest;
import com.vaadin.flow.server.VaadinServletResponse;

/**
 * Performs a programmatic login from a Vaadin view.
 *
 * <p>Vaadin's stock login components submit only a username and a password, but this demo needs
 * a third field — the workspace — because the same email may exist in several tenants. The
 * login view therefore collects all three and calls this component, which folds the workspace
 * and email into the composite {@code workspace/email} username that
 * {@link DemoUserDetailsService} understands.
 *
 * <p>Storing the resulting context in the {@link SecurityContextRepository} is what makes the
 * login survive beyond the current request; without it the user would appear authenticated for
 * exactly one round trip.
 *
 * <p>This is the demo's single credential-accepting path, so it is also where the framework's
 * email-verification gate is enforced: once the credentials have been accepted, an unverified
 * account is refused before a {@link SecurityContext} is established. The check deliberately
 * runs <em>after</em> the {@link AuthenticationManager} has verified the password — checking
 * earlier would answer "email not verified" for a wrong password as well and reveal whether
 * the account exists.
 */
@Component
public class DemoAuthenticator {

    private final AuthenticationManager      authenticationManager;
    private final SecurityContextRepository securityContextRepository;
    private final EmailVerificationEnforcer  emailVerificationEnforcer;

    public DemoAuthenticator(AuthenticationManager authenticationManager,
                             SecurityContextRepository securityContextRepository,
                             EmailVerificationEnforcer emailVerificationEnforcer) {
        this.authenticationManager     = Objects.requireNonNull(authenticationManager);
        this.securityContextRepository = Objects.requireNonNull(securityContextRepository);
        this.emailVerificationEnforcer = Objects.requireNonNull(emailVerificationEnforcer);
    }

    /**
     * Authenticates and establishes the session.
     *
     * @throws org.springframework.security.core.AuthenticationException if the credentials or
     *         the workspace are not valid, or if the account's email address is not verified
     */
    public void login(String workspace, String email, String password) {
        Authentication authentication = authenticate(workspace, email, password);

        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);

        securityContextRepository.saveContext(context,
                VaadinServletRequest.getCurrent().getHttpServletRequest(),
                VaadinServletResponse.getCurrent().getHttpServletResponse());
    }

    /**
     * Verifies the credentials and applies the email-verification gate, without touching the
     * security context or the HTTP session.
     */
    Authentication authenticate(String workspace, String email, String password) {
        Authentication request = new UsernamePasswordAuthenticationToken(
                workspace.trim() + "/" + email.trim(), password);

        Authentication authentication = authenticationManager.authenticate(request);

        // Only tenant memberships are gated: the platform operator authenticates with a plain
        // Spring User that carries no tenant and no membership row.
        if (authentication.getPrincipal() instanceof TenantAwareUserDetails principal) {
            emailVerificationEnforcer.checkAuthenticationAllowed(
                    principal.getTenantDetails(), principal.getUsername());
        }
        return authentication;
    }
}

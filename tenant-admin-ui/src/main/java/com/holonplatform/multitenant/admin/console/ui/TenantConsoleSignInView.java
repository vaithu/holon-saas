package com.holonplatform.multitenant.admin.console.ui;

import com.holonplatform.multitenant.admin.console.TenantConsoleProperties;
import com.holonplatform.multitenant.admin.console.TenantConsoleSignInService;
import com.holonplatform.multitenant.admin.console.internal.ConsoleRoutes;
import com.holonplatform.vaadin.flow.components.CssClasses;
import com.iyensoft.vaadin.flow.components.Components;
import com.iyensoft.vaadin.flow.components.SignInPage;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.server.auth.AnonymousAllowed;

/**
 * The operator sign-in page.
 *
 * <p>Built from the framework's {@code SignInPage}, so it looks and behaves like every other
 * sign-in screen an application gets from the same framework. Only the parts an operator console
 * has no use for are switched off: social providers, self-service sign-up, password recovery and
 * "keep me logged in" - the console's session is the application's session, and none of those
 * belongs to it.
 *
 * <p>Signing in succeeds into a full page load rather than a router navigation: the session was
 * just authenticated, and the console's guards have to run again against the new principal.
 */
@AnonymousAllowed
@PageTitle("Sign in — Tenant console")
public final class TenantConsoleSignInView extends Div {

	public TenantConsoleSignInView(TenantConsoleSignInService signIn, TenantConsoleProperties properties) {
		String consolePath = "/" + ConsoleRoutes.normalize(properties.getBasePath());

		SignInPage page = Components.signInPage()
				.heading("Operator sign-in")
				.subtitle("Sign in with a platform operator account to administer tenants.")
				.socialLogin(false)
				.signUp(false)
				.forgotPassword(false)
				.keepLoggedIn(false)
				.branding(false)
				.styleName(CssClasses.CLASS_IYEN_SIGNIN_BOXED)
				.build();

		// The form's identifier field is an email field, so an operator account is identified by an
		// email address - which is how the platform identifies accounts everywhere else.
		page.setAuthenticator((email, password, keepLoggedIn) -> signIn.signIn(email, password)
				? SignInPage.AuthenticationResult.success()
				: SignInPage.AuthenticationResult.invalidCredentials("Invalid operator email or password."));
		page.setOnSuccess(() -> UI.getCurrent().getPage().setLocation(consolePath));

		add(page);
	}
}

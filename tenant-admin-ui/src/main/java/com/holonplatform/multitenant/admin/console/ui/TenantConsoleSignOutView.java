package com.holonplatform.multitenant.admin.console.ui;

import com.holonplatform.multitenant.admin.console.TenantConsoleProperties;
import com.holonplatform.multitenant.admin.console.TenantConsoleSignInService;
import com.holonplatform.multitenant.admin.console.internal.ConsoleRoutes;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.server.auth.AnonymousAllowed;

/**
 * Signs the operator out and returns to the sign-in page.
 *
 * <p>It exists so that an application does not have to build a sign-out control into its own shell
 * just to end the console's session. Navigating here invalidates the session, so the next console
 * request is anonymous again.
 *
 * <p>Reaching this route is a navigation like any other, which means a third-party page can end an
 * operator's session by linking to it. That is an annoyance rather than an exposure - nothing is
 * granted - but an application that would rather not allow it can leave the route unused and post
 * to Spring Security's own {@code /logout} from its shell instead.
 */
@AnonymousAllowed
@PageTitle("Sign out — Tenant console")
public final class TenantConsoleSignOutView extends Div {

	public TenantConsoleSignOutView(TenantConsoleSignInService signIn, TenantConsoleProperties properties) {
		String signInPath = "/" + ConsoleRoutes.normalize(properties.getSignInPath());

		// On attach rather than in the constructor: the session to invalidate belongs to the request
		// that rendered this view, which exists once the view is attached.
		addAttachListener(event -> {
			signIn.signOut();
			event.getUI().getPage().setLocation(signInPath);
		});
	}
}

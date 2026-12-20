package com.holonplatform.multitenant.admin.console.internal;

import java.util.Objects;

import com.holonplatform.multitenant.admin.console.TenantConsoleProperties;
import com.holonplatform.multitenant.admin.console.ui.TenantConsoleSignInView;
import com.holonplatform.multitenant.admin.console.ui.TenantConsoleSignOutView;
import com.vaadin.flow.router.RouteConfiguration;
import com.vaadin.flow.server.ServiceInitEvent;
import com.vaadin.flow.server.VaadinService;
import com.vaadin.flow.server.VaadinServiceInitListener;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Routes the console's sign-in and sign-out views.
 *
 * <p>Unlike the console screens these two are registered <em>without</em> the application's layout:
 * a sign-in page inside the operator shell would show the navigation of a console the caller has
 * not been admitted to yet, and the shell's own access rules would guard the very page that has to
 * stay reachable anonymously.
 */
class TenantConsoleSignInRouteRegistrar implements VaadinServiceInitListener {

	private static final Logger log = LoggerFactory.getLogger(TenantConsoleSignInRouteRegistrar.class);

	private final TenantConsoleProperties properties;

	TenantConsoleSignInRouteRegistrar(TenantConsoleProperties properties) {
		this.properties = Objects.requireNonNull(properties, "properties must not be null");
	}

	@Override
	public void serviceInit(ServiceInitEvent event) {
		VaadinService service = event.getSource();
		RouteConfiguration routes = ConsoleRoutes.registry(service);
		String signIn = ConsoleRoutes.normalize(properties.getSignInPath());
		String signOut = ConsoleRoutes.normalize(properties.getSignOutPath());
		ConsoleRoutes.register(service, routes, signIn, TenantConsoleSignInView.class, null);
		ConsoleRoutes.register(service, routes, signOut, TenantConsoleSignOutView.class, null);
		log.info("Tenant console sign-in registered at '{}' and sign-out at '{}'", signIn, signOut);
	}
}

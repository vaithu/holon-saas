package com.holonplatform.multitenant.admin.console.internal;

import java.util.List;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.router.RouteConfiguration;
import com.vaadin.flow.router.RouterLayout;
import com.vaadin.flow.server.VaadinService;
import com.vaadin.flow.server.startup.ApplicationRouteRegistry;

/**
 * The route registration the console's registrars share.
 *
 * <p>Kept in one place because the rules are easy to get subtly wrong: a path is registered
 * without its slashes, a second servlet or a dev-mode re-initialisation must not register the same
 * view twice, and registration needs the current service bound even while a service initialises
 * its listeners.
 */
public final class ConsoleRoutes {

	private ConsoleRoutes() {
	}

	/**
	 * Strips the leading and trailing slashes of a configured route path.
	 *
	 * @param path the configured path
	 * @return the path as Vaadin registers it
	 * @throws IllegalArgumentException when nothing is left: a blank route prefix would register a
	 *                                  route at the root of the application
	 */
	public static String normalize(String path) {
		String normalized = path == null ? "" : path.trim();
		while (normalized.startsWith("/")) {
			normalized = normalized.substring(1);
		}
		while (normalized.endsWith("/")) {
			normalized = normalized.substring(0, normalized.length() - 1);
		}
		if (normalized.isEmpty()) {
			throw new IllegalArgumentException("A console route path must name a route");
		}
		return normalized;
	}

	/** The route registry of the service being initialised. */
	static RouteConfiguration registry(VaadinService service) {
		return RouteConfiguration.forRegistry(ApplicationRouteRegistry.getInstance(service.getContext()));
	}

	/**
	 * Registers one route, unless the view is already registered.
	 *
	 * @param service the service being initialised
	 * @param routes  the registry to register in
	 * @param path    the route path, already normalized
	 * @param view    the route target
	 * @param layout  the parent layout, or {@code null} for a view that renders on its own
	 */
	static void register(VaadinService service, RouteConfiguration routes, String path,
			Class<? extends Component> view, Class<? extends RouterLayout> layout) {
		if (routes.isRouteRegistered(view)) {
			// A second servlet (or a dev-mode re-initialisation) must not register the same view twice.
			return;
		}
		// Route registration asks the current service for the client-side routes, which is not
		// bound while a service initialises its listeners; binding it here keeps the call safe.
		VaadinService previous = VaadinService.getCurrent();
		if (previous == null) {
			VaadinService.setCurrent(service);
		}
		try {
			if (layout == null) {
				routes.setRoute(path, view);
			} else {
				// The List overload: the varargs one creates a generic array and warns for it.
				routes.setRoute(path, view, List.of(layout));
			}
		} catch (RuntimeException e) {
			throw new IllegalStateException("Could not register the tenant console route '" + path + "' for "
					+ view.getName() + ": another route already claims it", e);
		} finally {
			if (previous == null) {
				VaadinService.setCurrent(null);
			}
		}
	}
}

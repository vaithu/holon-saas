package com.holonplatform.multitenant.admin.console.internal;

import java.util.Objects;

import com.holonplatform.multitenant.admin.console.TenantConsoleProperties;
import com.holonplatform.multitenant.admin.console.ui.TenantDetailView;
import com.holonplatform.multitenant.admin.console.ui.TenantEditView;
import com.holonplatform.multitenant.admin.console.ui.TenantProvisioningView;
import com.holonplatform.multitenant.admin.console.ui.TenantsListView;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.router.RouteConfiguration;
import com.vaadin.flow.router.RouterLayout;
import com.vaadin.flow.server.ServiceInitEvent;
import com.vaadin.flow.server.VaadinService;
import com.vaadin.flow.server.VaadinServiceInitListener;
import com.vaadin.flow.server.startup.ApplicationRouteRegistry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Routes the console's views into the application's own layout.
 *
 * <p>The module ships no layout and no {@code @Route} annotation: an annotated route would have to
 * name the layout at compile time, and the layout belongs to the application. Registering the
 * routes at service init keeps the module inert until {@code holon.tenant.console.layout} names
 * that layout, and lets an application change the prefix without touching the views.
 *
 * <p>The views are deliberately not Spring beans: a route target is created per navigation, and a
 * singleton bean would hand one screen to two browser tabs.
 */
class TenantConsoleRouteRegistrar implements VaadinServiceInitListener {

	private static final Logger log = LoggerFactory.getLogger(TenantConsoleRouteRegistrar.class);

	private final TenantConsoleProperties properties;

	TenantConsoleRouteRegistrar(TenantConsoleProperties properties) {
		this.properties = Objects.requireNonNull(properties, "properties must not be null");
	}

	@Override
	public void serviceInit(ServiceInitEvent event) {
		// Resolved here rather than when the bean is created: a registrar that exists but registers
		// nothing is the inert state, and a bean method that returns null to express it is a
		// NullBean the container still knows by name.
		String layoutName = properties.getLayout();
		if (layoutName == null || layoutName.isBlank()) {
			log.info("holon.tenant.console.layout is not set: the tenant console registers no route.");
			return;
		}
		Class<? extends RouterLayout> layout = layoutClass(layoutName.trim());

		VaadinService service = event.getSource();
		RouteConfiguration routes = RouteConfiguration
				.forRegistry(ApplicationRouteRegistry.getInstance(service.getContext()));
		String base = normalize(properties.getBasePath());
		register(service, routes, base, TenantsListView.class, layout);
		register(service, routes, base + "/new", TenantProvisioningView.class, layout);
		register(service, routes, base + "/:id", TenantDetailView.class, layout);
		register(service, routes, base + "/:id/edit", TenantEditView.class, layout);
		log.info("Tenant console routes registered under '{}' in layout {}", base, layout.getName());
	}

	private static Class<? extends RouterLayout> layoutClass(String name) {
		Class<?> type;
		try {
			type = Class.forName(name, false, TenantConsoleRouteRegistrar.class.getClassLoader());
		} catch (ClassNotFoundException e) {
			throw new IllegalStateException("holon.tenant.console.layout=" + name + " is not on the classpath", e);
		}
		if (!RouterLayout.class.isAssignableFrom(type)) {
			throw new IllegalStateException("holon.tenant.console.layout=" + name + " is not a "
					+ RouterLayout.class.getName() + ": the console routes its views into the application's layout");
		}
		@SuppressWarnings("unchecked")
		Class<? extends RouterLayout> layout = (Class<? extends RouterLayout>) type;
		return layout;
	}

	private void register(VaadinService service, RouteConfiguration routes, String path,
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
			routes.setRoute(path, view, layout);
		} catch (RuntimeException e) {
			throw new IllegalStateException("Could not register the tenant console route '" + path + "' for "
					+ view.getName() + ": another route already claims it", e);
		} finally {
			if (previous == null) {
				VaadinService.setCurrent(null);
			}
		}
	}

	private static String normalize(String basePath) {
		String base = basePath == null ? "" : basePath.trim();
		while (base.startsWith("/")) {
			base = base.substring(1);
		}
		while (base.endsWith("/")) {
			base = base.substring(0, base.length() - 1);
		}
		if (base.isEmpty()) {
			throw new IllegalArgumentException("holon.tenant.console.base-path must name a route prefix");
		}
		return base;
	}
}

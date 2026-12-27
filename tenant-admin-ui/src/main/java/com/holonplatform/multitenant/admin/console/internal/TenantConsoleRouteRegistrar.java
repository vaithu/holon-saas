package com.holonplatform.multitenant.admin.console.internal;

import java.util.Objects;

import com.holonplatform.multitenant.admin.console.TenantConsoleProperties;
import com.holonplatform.multitenant.admin.console.ui.TenantAttentionView;
import com.holonplatform.multitenant.admin.console.ui.TenantDetailView;
import com.holonplatform.multitenant.admin.console.ui.TenantInvoiceView;
import com.holonplatform.multitenant.admin.console.ui.TenantInvoicesView;
import com.holonplatform.multitenant.admin.console.ui.TenantJobRunsView;
import com.holonplatform.multitenant.admin.console.ui.TenantEditView;
import com.holonplatform.multitenant.admin.console.ui.TenantProvisioningView;
import com.holonplatform.multitenant.admin.console.ui.TenantReceiptView;
import com.holonplatform.multitenant.admin.console.ui.TenantRetentionView;
import com.holonplatform.multitenant.admin.console.ui.TenantsListView;
import com.vaadin.flow.router.RouteConfiguration;
import com.vaadin.flow.router.RouterLayout;
import com.vaadin.flow.server.ServiceInitEvent;
import com.vaadin.flow.server.VaadinService;
import com.vaadin.flow.server.VaadinServiceInitListener;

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
		RouteConfiguration routes = ConsoleRoutes.registry(service);
		String base = ConsoleRoutes.normalize(properties.getBasePath());
		ConsoleRoutes.register(service, routes, base, TenantsListView.class, layout);
		ConsoleRoutes.register(service, routes, base + "/new", TenantProvisioningView.class, layout);
		// Registered before the parameterised detail route on purpose: "attention" must not be read
		// as a tenant id by a router that matches in registration order.
		ConsoleRoutes.register(service, routes, base + "/attention", TenantAttentionView.class, layout);
		ConsoleRoutes.register(service, routes, base + "/retention", TenantRetentionView.class, layout);
		// Registered before the parameterised detail route on purpose: "jobs" must not be read as
		// a tenant id by a router that matches in registration order.
		ConsoleRoutes.register(service, routes, base + "/jobs", TenantJobRunsView.class, layout);
		ConsoleRoutes.register(service, routes, base + "/:id", TenantDetailView.class, layout);
		ConsoleRoutes.register(service, routes, base + "/:id/edit", TenantEditView.class, layout);
		// The receipt is a route of its own so it can be printed and linked: a dialog cannot be
		// printed without the screen behind it.
		ConsoleRoutes.register(service, routes, base + "/:id/receipts/:invoiceId", TenantReceiptView.class, layout);
		// An invoice has its own list and its own screen: the lines, the receipt and the refunds of
		// one invoice are too much for a panel on the tenant's billing tab, and a route can be linked.
		ConsoleRoutes.register(service, routes, base + "/:id/invoices", TenantInvoicesView.class, layout);
		ConsoleRoutes.register(service, routes, base + "/:id/invoices/:invoiceId", TenantInvoiceView.class, layout);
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
}

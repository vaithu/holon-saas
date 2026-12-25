package com.holonplatform.multitenant.harness.ui;

import com.holonplatform.multitenant.admin.console.ui.TenantsListView;
import com.holonplatform.multitenant.harness.ui.views.OverviewView;
import com.holonplatform.vaadin.flow.util.LucideIcon;
import com.iyensoft.vaadin.flow.components.Components;
import com.iyensoft.vaadin.flow.components.SideNavModel;
import com.iyensoft.vaadin.flow.enums.MaterialAppBarVariant;
import com.iyensoft.vaadin.flow.utils.responsive.MobileNative;
import com.vaadin.flow.component.applayout.AppLayout;
import com.vaadin.flow.component.applayout.DrawerToggle;
import com.vaadin.flow.component.avatar.Avatar;
import com.vaadin.flow.component.html.Span;

/**
 * The application shell: the layout every console screen is routed into.
 *
 * <p>The shell belongs to the application, not to the reusable console module — the module only
 * contributes views. This mirrors the framework demo, where each view declares
 * {@code @Route(value = "...", layout = DemoMainLayout.class)} and the layout owns navigation, the
 * app bar and the phone tab bar.
 */
public final class HarnessLayout extends AppLayout {

	/**
	 * The navigation menu, declared once as data and shared by every UI: the browser renders it, so
	 * the server holds no component per entry. Every target must be a registered route, because the
	 * model resolves its URLs through {@code RouteConfiguration}.
	 */
	private static final SideNavModel MENU = SideNavModel.builder()
			.item("Overview", OverviewView.class, LucideIcon.HOME)
			// The console's views carry no @Route: the module registers them at service init under the
			// prefix the application configured, so the entry names that prefix. A class-based entry
			// would be resolved while this class initialises, before any route is registered.
			.item("Tenants", "tenants", "vaadin:users")
			// The operations screen: a static route under the console's prefix, named the same way
			// the tenant entry is, because the module registers its routes after this class loads.
			.item("Attention", "tenants/attention", "vaadin:warning")
			.item("Retention", "tenants/retention", "vaadin:clock")
			// The scheduled jobs screen: when each platform job last ran, and how it ended.
			.item("Jobs", "tenants/jobs", "vaadin:cog")
			.build();

	public HarnessLayout() {

		// Phone behaviour for every view in this shell: global stylesheet, ViewModeContext kept in
		// sync app-wide before any child view builds its content, bottom-navbar marker.
		MobileNative.install(this);

		// Sidebar nav: one element, rendered in the browser from the shared MENU — the demo's shell.
		var nav = Components.appSideNav(MENU)
				.brand("Tenant console")
				.searchable("Filter")
				.sections()
				.collapsible()
				.footer("dev harness");

		var appBar = Components.materialAppBar()
				.variant(MaterialAppBarVariant.SEARCH)
				.centered()
				.leading(new DrawerToggle())
				.headline(new Span("Tenant console"))
				.build();
		appBar.addToTrailing(new Avatar("Operator"));

		setPrimarySection(AppLayout.Section.DRAWER);
		// On phones the bottom tab bar replaces the app bar in this navbar (hidden on desktop).
		var tabBar = Components.bottomTabBar()
				.exactTab(LucideIcon.HOME, "Overview", OverviewView.class)
				// Not exact: the tenant detail and the tenant forms belong to this tab too. The link
				// resolves the view's route when it renders, by which time the module has registered it.
				.tab(LucideIcon.USERS, "Tenants", TenantsListView.class);
		addToNavbar(true, appBar, tabBar);
		addToDrawer(nav);
	}
}

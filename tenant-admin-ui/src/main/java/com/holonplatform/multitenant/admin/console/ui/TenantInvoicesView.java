package com.holonplatform.multitenant.admin.console.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.admin.console.InvoiceSummary;
import com.holonplatform.multitenant.admin.console.TenantConsoleProperties;
import com.holonplatform.multitenant.admin.console.TenantConsoleService;
import com.holonplatform.vaadin.flow.util.LucideIcon;
import com.iyensoft.vaadin.flow.components.AccessPolicy;
import com.iyensoft.vaadin.flow.components.Alert;
import com.iyensoft.vaadin.flow.components.ComponentView;
import com.iyensoft.vaadin.flow.components.Components;
import com.iyensoft.vaadin.flow.components.KeyValueList;
import com.iyensoft.vaadin.flow.components.utils.UIUtils;
import com.vaadin.flow.component.AttachEvent;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.breadcrumbs.BreadcrumbsItem;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.BeforeEnterObserver;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.RouteParam;
import com.vaadin.flow.router.RouteParameters;

/**
 * One tenant's invoices, newest first, as a screen of its own.
 *
 * <p>This is deliberately not an {@code entityList}: that component offers a search box, sortable
 * columns and row positions, and the platform can answer none of them for invoices - it reads a
 * tenant's invoices as a bounded page and counts them. A list that offered a search it could not
 * honour would be lying about what it shows, so the screen shows one page at a time, says which
 * page, and offers no search and no sort.
 *
 * <p>Each row opens the invoice, where its lines, its receipt and its refunds are.
 */
@PageTitle("Invoices — Tenant console")
public final class TenantInvoicesView extends ComponentView implements BeforeEnterObserver {

	private final TenantConsoleService service;
	private final TenantConsoleProperties properties;

	public TenantInvoicesView(TenantConsoleService service, TenantConsoleProperties properties) {
		this.service = service;
		this.properties = properties;
	}

	@Override
	protected void onAttach(AttachEvent event) {
		super.onAttach(event);
		TenantsListView.pendingNotice(event);
	}

	@Override
	public void beforeEnter(BeforeEnterEvent event) {
		if (!AccessPolicy.current().permits(AccessPolicy.key(TenantConsoleService.RESOURCE, AccessPolicy.READ))) {
			// The list is guarded by the same permission; a direct link must not be a way around it.
			event.forwardTo("");
			return;
		}
		String tenantId = event.getRouteParameters().get("id").orElse(null);
		removeAll();
		if (tenantId == null) {
			add(problem("No tenant", "This link names no tenant."));
			return;
		}
		render(tenantId, 0);
	}

	private void render(String tenantId, int offset) {
		removeAll();

		Optional<TenantDetails> tenant;
		try {
			tenant = service.findById(tenantId);
		} catch (RuntimeException e) {
			add(problem("The tenant could not be read", TenantsListView.message(e)));
			return;
		}
		if (tenant.isEmpty()) {
			add(problem("No tenant", "No tenant '" + tenantId + "' is in the registry."));
			return;
		}

		add(Components.materialHeader()
				.breadcrumb(new BreadcrumbsItem("Tenants", TenantsListView.class))
				.headline("Invoices", Components.span().text(tenantId).build())
				.subtitle(Components.span()
						.text("What was billed to " + TenantsListView.display(tenant.get()) + ", newest first").build())
				.build());

		if (!service.billingSupported()) {
			add(problem("Billing is not available",
					"This deployment has no billing module, so there are no invoices to show."));
			add(backToTenant(tenantId));
			return;
		}

		int pageSize = Math.max(1, properties.getInvoicePageSize());
		long total;
		List<InvoiceSummary> page;
		try {
			total = service.invoiceCount(tenantId);
			page = service.invoices(tenantId, offset, pageSize);
		} catch (RuntimeException e) {
			// An empty list would read as "nothing was billed", which is a different answer.
			add(problem("The invoices could not be read", TenantsListView.message(e)));
			add(backToTenant(tenantId));
			return;
		}

		add(Components.alert(Alert.Variant.INFO)
				.icon(LucideIcon.INFO.create())
				.title("What this list shows")
				.description("The tenant's invoices, newest first, one bounded page at a time. The platform answers "
						+ "no text search and no sort over invoices, so this screen offers neither: a search box here "
						+ "would have to pretend. Each row opens the invoice, where its lines, its receipt and its "
						+ "refunds are.")
				.build());

		KeyValueList rows = Components.keyValueList();
		if (page.isEmpty()) {
			rows.addItem("No invoices here", total == 0 ? "Nothing was billed to this tenant."
					: "This page is past the end of the list.");
		}
		for (InvoiceSummary invoice : page) {
			rows.addItem(invoice.invoiceId(),
					Components.layout(
							Components.span().text(Timestamps.when(invoice.issuedAt()) + " · "
									+ UIUtils.formatMoney(invoice.amountDue(), invoice.currency())).build(),
							Components.statusBadge(TenantsListView.text(invoice.status()),
									TenantDetailView.invoiceTone(invoice.status())),
							Components.button().text("Open").icon(LucideIcon.ARROW_RIGHT)
									.withClickListener(event -> UI.getCurrent().navigate(TenantInvoiceView.class,
											TenantInvoiceView.parameters(tenantId, invoice.invoiceId())))
									.build())
							.horizontal().spacing().wrap().build());
		}
		add(rows);

		List<Component> pager = new ArrayList<>();
		pager.add(Components.button().text("Newer").icon(LucideIcon.CHEVRON_LEFT)
				.enabled(offset > 0)
				.withClickListener(event -> render(tenantId, Math.max(0, offset - pageSize)))
				.build());
		pager.add(Components.button().text("Older").icon(LucideIcon.CHEVRON_RIGHT)
				.enabled(offset + page.size() < total)
				.withClickListener(event -> render(tenantId, offset + pageSize))
				.build());
		pager.add(Components.span().text(range(offset, page.size(), total)).build());
		pager.add(backToTenant(tenantId));
		add(Components.layout(pager.toArray(new Component[0])).horizontal().spacing().wrap().build());
	}

	/** Which rows of how many this page shows, said rather than left to be counted. */
	private static String range(int offset, int shown, long total) {
		if (total == 0) {
			return "No invoices";
		}
		if (shown == 0) {
			return "Past the end of " + total + (total == 1 ? " invoice" : " invoices");
		}
		return "Showing " + (offset + 1) + "–" + (offset + shown) + " of " + total
				+ (total == 1 ? " invoice" : " invoices");
	}

	private static Component backToTenant(String tenantId) {
		return Components.button().text("Back to " + tenantId).icon(LucideIcon.ARROW_LEFT)
				.withClickListener(event -> UI.getCurrent().navigate(TenantDetailView.class, parameters(tenantId)))
				.build();
	}

	private static Component problem(String title, String description) {
		return Components.alert(Alert.Variant.WARNING)
				.icon(LucideIcon.TRIANGLE_ALERT.create())
				.title(title)
				.description(description)
				.build();
	}

	/** The route parameters this view is registered with, for a caller that wants to link to it. */
	static RouteParameters parameters(String tenantId) {
		return new RouteParameters(new RouteParam("id", tenantId));
	}
}

package com.holonplatform.multitenant.admin.console.ui;

import java.util.List;
import java.util.Optional;

import com.holonplatform.multitenant.admin.console.InvoiceLineSummary;
import com.holonplatform.multitenant.admin.console.PaymentReceiptSummary;
import com.holonplatform.multitenant.admin.console.TenantConsoleProperties;
import com.holonplatform.multitenant.admin.console.TenantConsoleService;
import com.holonplatform.vaadin.flow.util.LucideIcon;
import com.iyensoft.vaadin.flow.components.AccessPolicy;
import com.iyensoft.vaadin.flow.components.Alert;
import com.iyensoft.vaadin.flow.components.ComponentView;
import com.iyensoft.vaadin.flow.components.Components;
import com.iyensoft.vaadin.flow.components.KeyValueList;
import com.iyensoft.vaadin.flow.components.utils.UIUtils;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.breadcrumbs.BreadcrumbsItem;
import com.vaadin.flow.component.html.Anchor;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.BeforeEnterObserver;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.RouteParam;
import com.vaadin.flow.router.RouteParameters;
import com.vaadin.flow.server.streams.DownloadHandler;

/**
 * The receipt of one settled invoice, as a screen of its own so it can be printed and linked.
 *
 * <p>It reads the stored receipt - the record the platform wrote when the payment was verified - and
 * the invoice's own lines. Nothing here recomputes anything: a receipt that disagreed with the
 * invoice would be worse than no receipt.
 *
 * <p>Two ways to take it away: the print button prints this screen, and the download is a standalone
 * HTML document with its own print stylesheet, which is the one to send to a customer.
 */
@PageTitle("Payment receipt — Tenant console")
public final class TenantReceiptView extends ComponentView implements BeforeEnterObserver {

	private final TenantConsoleService service;
	private final TenantConsoleProperties properties;

	public TenantReceiptView(TenantConsoleService service, TenantConsoleProperties properties) {
		this.service = service;
		this.properties = properties;
	}

	@Override
	public void beforeEnter(BeforeEnterEvent event) {
		if (!AccessPolicy.current().permits(AccessPolicy.key(TenantConsoleService.RESOURCE, AccessPolicy.READ))) {
			event.forwardTo("");
			return;
		}
		String tenantId = event.getRouteParameters().get("id").orElse(null);
		String invoiceId = event.getRouteParameters().get("invoiceId").orElse(null);
		removeAll();
		if (tenantId == null || invoiceId == null) {
			add(notFound("This receipt link names no invoice."));
			return;
		}
		Optional<PaymentReceiptSummary> receipt;
		try {
			receipt = service.paymentReceipt(tenantId, invoiceId);
		} catch (RuntimeException e) {
			add(notFound("The receipt could not be read: " + TenantsListView.message(e)));
			return;
		}
		if (receipt.isEmpty()) {
			add(notFound("No receipt was issued for invoice " + invoiceId + ". A receipt is written when an invoice "
					+ "is settled, so an unpaid invoice has none."));
			return;
		}
		render(tenantId, receipt.get());
	}

	private void render(String tenantId, PaymentReceiptSummary receipt) {
		add(Components.materialHeader()
				.breadcrumb(new BreadcrumbsItem("Tenants", TenantsListView.class))
				.headline("Payment receipt", Components.span().text(receipt.receiptId()).build())
				.subtitle(Components.span().text("Invoice " + receipt.invoiceId() + " · " + receipt.tenantId()).build())
				.build());

		KeyValueList facts = Components.keyValueList().asFields()
				.addItem("Receipt", receipt.receiptId())
				.addItem("Tenant", receipt.tenantId())
				.addItem("Invoice", receipt.invoiceId())
				.addItem("Amount paid", UIUtils.formatMoney(receipt.amount(), receipt.currency()))
				.addItem("Paid at", Timestamps.when(receipt.paidAt()))
				.addItem("Receipt issued", Timestamps.when(receipt.issuedAt()))
				.addItem("Provider", text(receipt.providerId()))
				.addItem("Provider charge", text(receipt.providerChargeRef()))
				.addItem("For", text(receipt.description()));

		List<InvoiceLineSummary> lines;
		try {
			lines = service.invoiceLines(tenantId, receipt.invoiceId());
		} catch (RuntimeException e) {
			lines = List.of();
			TenantsListView.problem("The invoice lines could not be read: " + TenantsListView.message(e));
		}
		KeyValueList what = Components.keyValueList();
		if (lines.isEmpty()) {
			what.addItem("No lines", "This invoice was issued without line items");
		}
		for (InvoiceLineSummary line : lines) {
			what.addItem(line.lineNumber() + " · " + line.description(),
					UIUtils.formatMoney(line.amount(), line.currency()));
		}

		List<Component> actions = new java.util.ArrayList<>();
		actions.add(Components.button().text("Print").icon(LucideIcon.PRINTER)
				.withClickListener(event -> UI.getCurrent().getPage().executeJs("window.print()")).build());
		Optional<DownloadHandler> download = service.receiptDownload(tenantId, receipt.invoiceId());
		// A download handler serves the document as an attachment, so no download attribute is needed.
		download.ifPresent(handler -> actions.add(new Anchor(handler, "Download the receipt (HTML)")));
		actions.add(Components.button().text("Back to " + tenantId).icon(LucideIcon.ARROW_LEFT)
				.withClickListener(event -> UI.getCurrent().navigate(backTo(tenantId))).build());
		add(Components.layout(actions.toArray(new Component[0])).horizontal().spacing().wrap().build());

		add(Components.detailPanel("What was paid").content(facts).build());
		add(Components.detailPanel("Invoice lines").content(what).build());
		add(Components.alert(Alert.Variant.INFO)
				.icon(LucideIcon.INFO.create())
				.title("What this record is")
				.description("The receipt was written once, when the platform verified the payment, and is never "
						+ "changed. The amount and currency are the invoice's own; the lines are the invoice's own.")
				.build());
	}

	private String backTo(String tenantId) {
		String base = properties.getBasePath() == null ? "tenants" : properties.getBasePath();
		while (base.startsWith("/")) {
			base = base.substring(1);
		}
		while (base.endsWith("/")) {
			base = base.substring(0, base.length() - 1);
		}
		return base + "/" + tenantId;
	}

	private static com.vaadin.flow.component.Component notFound(String message) {
		return Components.alert(Alert.Variant.WARNING)
				.icon(LucideIcon.TRIANGLE_ALERT.create())
				.title("No receipt")
				.description(message)
				.build();
	}

	private static String text(String value) {
		return value == null || value.isBlank() ? "—" : value;
	}

	/** The route parameters this view is registered with, for a caller that wants to link to it. */
	static RouteParameters parameters(String tenantId, String invoiceId) {
		return new RouteParameters(new RouteParam("id", tenantId), new RouteParam("invoiceId", invoiceId));
	}
}

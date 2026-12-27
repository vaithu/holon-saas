package com.holonplatform.multitenant.admin.console.ui;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.admin.console.InvoiceLineSummary;
import com.holonplatform.multitenant.admin.console.InvoiceSummary;
import com.holonplatform.multitenant.admin.console.PaymentReceiptSummary;
import com.holonplatform.multitenant.admin.console.PaymentRefundSummary;
import com.holonplatform.multitenant.admin.console.TenantConsoleService;
import com.holonplatform.vaadin.flow.util.LucideIcon;
import com.iyensoft.vaadin.flow.components.AccessPolicy;
import com.iyensoft.vaadin.flow.components.Alert;
import com.iyensoft.vaadin.flow.components.ComponentView;
import com.iyensoft.vaadin.flow.components.Components;
import com.iyensoft.vaadin.flow.components.Highlight.AccentColor;
import com.iyensoft.vaadin.flow.components.KeyValueList;
import com.iyensoft.vaadin.flow.components.Panel;
import com.iyensoft.vaadin.flow.components.utils.UIUtils;
import com.vaadin.flow.component.AttachEvent;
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
 * One invoice of one tenant: what it is, what it was for, the receipt a settled invoice was issued,
 * and every refund recorded against it.
 *
 * <p>Nothing here recomputes anything. The amount is the invoice's own, the lines are the invoice's
 * own, the receipt is the record the platform wrote when the payment was verified, and the refunds
 * are the records the platform wrote when money went back.
 */
@PageTitle("Invoice — Tenant console")
public final class TenantInvoiceView extends ComponentView implements BeforeEnterObserver {

	/**
	 * One state-to-colour declaration for the refund rows; a status with no entry stays neutral.
	 */
	private static final Map<String, AccentColor> REFUND_TONES = Map.of(
			"SUCCEEDED", AccentColor.SUCCESS,
			"REQUESTED", AccentColor.INFO,
			"PENDING", AccentColor.WARNING,
			"UNKNOWN", AccentColor.WARNING,
			"FAILED", AccentColor.ERROR);

	private final TenantConsoleService service;

	public TenantInvoiceView(TenantConsoleService service) {
		this.service = service;
	}

	@Override
	protected void onAttach(AttachEvent event) {
		super.onAttach(event);
		// A payment or a refund reloads this screen to show what it changed; the confirmation waits in
		// the session and is opened here, on the screen the reload builds.
		TenantsListView.pendingNotice(event);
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
			add(problem("No invoice", "This link names no invoice."));
			return;
		}
		render(tenantId, invoiceId);
	}

	private void render(String tenantId, String invoiceId) {
		Optional<TenantDetails> tenant;
		Optional<InvoiceSummary> invoice;
		try {
			tenant = service.findById(tenantId);
			invoice = service.invoice(tenantId, invoiceId);
		} catch (RuntimeException e) {
			add(problem("The invoice could not be read", TenantsListView.message(e)));
			return;
		}
		if (tenant.isEmpty()) {
			add(problem("No tenant", "No tenant '" + tenantId + "' is in the registry."));
			return;
		}
		if (invoice.isEmpty()) {
			add(problem("No invoice",
					"Tenant '" + tenantId + "' has no invoice '" + invoiceId + "'. An invoice id belongs to one tenant, "
							+ "so a link copied from another tenant's screen does not open this tenant's invoice."));
			return;
		}
		InvoiceSummary row = invoice.get();

		add(Components.materialHeader()
				.breadcrumb(new BreadcrumbsItem("Tenants", TenantsListView.class))
				.headline("Invoice " + row.invoiceId(),
						Components.statusBadge(TenantsListView.text(row.status()),
								TenantDetailView.invoiceTone(row.status())))
				.subtitle(Components.span().text(TenantsListView.display(tenant.get()) + " · issued "
						+ Timestamps.when(row.issuedAt())).build())
				.build());

		add(actions(tenant.get(), row));
		add(invoicePanel(row));
		add(linesPanel(tenantId, row));
		add(receiptPanel(tenantId, row));
		if (service.paymentOperationsSupported()) {
			add(refundsPanel(tenant.get(), row));
		}
	}

	private Component actions(TenantDetails tenant, InvoiceSummary invoice) {
		String tenantId = tenant.getTenantId();
		boolean paid = "PAID".equals(invoice.status());
		List<Component> actions = new ArrayList<>();
		actions.add(Components.button().text("Back to invoices").icon(LucideIcon.ARROW_LEFT)
				.withClickListener(event -> UI.getCurrent().navigate(TenantInvoicesView.class,
						TenantInvoicesView.parameters(tenantId)))
				.build());
		actions.add(Components.button().text("Back to " + tenantId).icon(LucideIcon.ARROW_LEFT)
				.withClickListener(event -> UI.getCurrent().navigate(TenantDetailView.class,
						TenantInvoicesView.parameters(tenantId)))
				.build());
		if (!paid) {
			// The dialog itself says why it cannot charge - no gateway, no payment method - rather
			// than the action being absent and the reason unknown.
			actions.add(Components.button().text("Pay").icon(LucideIcon.CREDIT_CARD).primary()
					.withClickListener(event -> PayInvoiceDialog.open(tenant, invoice, service,
							attempt -> TenantsListView.confirm("Invoice " + invoice.invoiceId()
									+ " is paid. The receipt is on this invoice.")))
					.build());
		}
		return Components.layout(actions.toArray(new Component[0])).horizontal().spacing().wrap().build();
	}

	private Component invoicePanel(InvoiceSummary invoice) {
		KeyValueList facts = Components.keyValueList().asFields()
				.addItem("Invoice", invoice.invoiceId())
				.addItem("Tenant", invoice.tenantId())
				.addItem("Status", TenantsListView.text(invoice.status()))
				.addItem("Amount due", UIUtils.formatMoney(invoice.amountDue(), invoice.currency()))
				.addItem("Currency", TenantsListView.text(invoice.currency()))
				.addItem("Issued", Timestamps.when(invoice.issuedAt()))
				.addItem("Paid at", Timestamps.when(invoice.paidAt()))
				.addItem("Reference", TenantsListView.text(invoice.externalRef()));
		return Components.detailPanel("Invoice")
				.details(Components.statusBadge(TenantsListView.text(invoice.status()),
						TenantDetailView.invoiceTone(invoice.status())))
				.content(facts)
				.build();
	}

	private Component linesPanel(String tenantId, InvoiceSummary invoice) {
		List<InvoiceLineSummary> lines;
		try {
			lines = service.invoiceLines(tenantId, invoice.invoiceId());
		} catch (RuntimeException e) {
			return Components.detailPanel("Lines")
					.content(Components.alert(Alert.Variant.WARNING)
							.icon(LucideIcon.TRIANGLE_ALERT.create())
							.title("The lines could not be read")
							.description(TenantsListView.message(e))
							.build())
					.build();
		}
		KeyValueList rows = Components.keyValueList();
		if (lines.isEmpty()) {
			rows.addItem("No lines", "This invoice was issued without line items");
		}
		for (InvoiceLineSummary line : lines) {
			rows.addItem(line.lineNumber() + " · " + line.description(),
					UIUtils.formatMoney(line.amount(), line.currency()) + metered(line));
		}
		return Components.detailPanel("Lines")
				.details(Components.span().text(lines.size() + (lines.size() == 1 ? " line" : " lines")).build())
				.content(rows)
				.build();
	}

	/** What a metered line was computed from, when the invoice recorded it. */
	private static String metered(InvoiceLineSummary line) {
		if (line.quantity() == null || line.unitPrice() == null) {
			return "";
		}
		return " · " + line.quantity().stripTrailingZeros().toPlainString() + " × "
				+ UIUtils.formatMoney(line.unitPrice(), line.currency());
	}

	private Component receiptPanel(String tenantId, InvoiceSummary invoice) {
		Optional<PaymentReceiptSummary> receipt;
		try {
			receipt = service.paymentReceipt(tenantId, invoice.invoiceId());
		} catch (RuntimeException e) {
			return Components.detailPanel("Receipt")
					.content(Components.alert(Alert.Variant.WARNING)
							.icon(LucideIcon.TRIANGLE_ALERT.create())
							.title("The receipt could not be read")
							.description(TenantsListView.message(e))
							.build())
					.build();
		}
		if (receipt.isEmpty()) {
			return Components.detailPanel("Receipt")
					.content(Components.alert(Alert.Variant.INFO)
							.icon(LucideIcon.INFO.create())
							.title("No receipt was issued")
							.description("The platform writes a receipt when it verifies the payment of an invoice, so "
									+ "an invoice that is not settled yet has none.")
							.build())
					.build();
		}
		PaymentReceiptSummary record = receipt.get();
		KeyValueList facts = Components.keyValueList().asFields()
				.addItem("Receipt", record.receiptId())
				.addItem("Amount paid", UIUtils.formatMoney(record.amount(), record.currency()))
				.addItem("Paid at", Timestamps.when(record.paidAt()))
				.addItem("Receipt issued", Timestamps.when(record.issuedAt()))
				.addItem("Provider", TenantsListView.text(record.providerId()))
				.addItem("Provider charge", TenantsListView.text(record.providerChargeRef()))
				.addItem("For", TenantsListView.text(record.description()));

		List<Component> actions = new ArrayList<>();
		actions.add(Components.button().text("Open the receipt").icon(LucideIcon.RECEIPT)
				.withClickListener(event -> UI.getCurrent().navigate(TenantReceiptView.class,
						TenantReceiptView.parameters(tenantId, invoice.invoiceId())))
				.build());
		// A download handler serves the document as an attachment, so no download attribute is needed.
		Optional<DownloadHandler> download = service.receiptDownload(tenantId, invoice.invoiceId());
		download.ifPresent(handler -> actions.add(new Anchor(handler, "Download the receipt (HTML)")));

		return Components.detailPanel("Receipt")
				.actions(actions.toArray(new Component[0]))
				.content(facts)
				.build();
	}

	private Component refundsPanel(TenantDetails tenant, InvoiceSummary invoice) {
		String tenantId = tenant.getTenantId();
		Optional<BigDecimal> refundable;
		List<PaymentRefundSummary> refunds;
		try {
			refundable = service.refundableAmount(tenantId, invoice.invoiceId());
			refunds = service.invoiceRefunds(tenantId, invoice.invoiceId());
		} catch (RuntimeException e) {
			return Components.detailPanel("Refunds")
					.content(Components.alert(Alert.Variant.WARNING)
							.icon(LucideIcon.TRIANGLE_ALERT.create())
							.title("The refunds could not be read")
							.description(TenantsListView.message(e))
							.build())
					.build();
		}

		KeyValueList rows = Components.keyValueList();
		if (refunds.isEmpty()) {
			rows.addItem("No refunds", "Nothing has been returned for this invoice");
		}
		for (PaymentRefundSummary refund : refunds) {
			rows.addItem("#" + refund.sequence() + " · " + UIUtils.formatMoney(refund.amount(), refund.currency()),
					Components.layout(
							Components.span().text(refundDetail(refund)).build(),
							Components.statusBadge(TenantsListView.text(refund.status()),
									REFUND_TONES.get(refund.status())))
							.horizontal().spacing().wrap().build());
		}

		Panel panel = Components.detailPanel("Refunds")
				.details(Components.span().text(refundable
						.map(value -> "Still refundable: " + UIUtils.formatMoney(value, invoice.currency()))
						.orElse("Nothing can be refunded")).build())
				.actions(Components.button().text("Refund…").icon(LucideIcon.ROTATE_CCW)
						.withClickListener(event -> RefundDialog.open(tenant, invoice, service,
								refund -> TenantsListView.confirm("Refund " + refund.refundId() + " of "
										+ UIUtils.formatMoney(refund.amount(), refund.currency()) + " was recorded for "
										+ "invoice " + invoice.invoiceId() + ".")))
						.build())
				.content(rows, refundNotice())
				.build();
		return panel;
	}

	/** What the refund record says, in the order an operator reads it. */
	private static String refundDetail(PaymentRefundSummary refund) {
		StringBuilder text = new StringBuilder();
		text.append("Requested ").append(Timestamps.when(refund.requestedAt()));
		if (refund.processedAt() != null) {
			text.append(" · answered ").append(Timestamps.when(refund.processedAt()));
		}
		if (refund.reason() != null && !refund.reason().isBlank()) {
			text.append(" · ").append(refund.reason());
		}
		if (refund.providerRefundRef() != null && !refund.providerRefundRef().isBlank()) {
			text.append(" · provider refund ").append(refund.providerRefundRef());
		}
		if (refund.message() != null && !refund.message().isBlank()) {
			text.append(" · ").append(refund.message());
		}
		return text.toString();
	}

	private static Component refundNotice() {
		return Components.alert(Alert.Variant.INFO)
				.icon(LucideIcon.INFO.create())
				.title("What a refund does, and does not do")
				.description("A refund returns money to the method that paid and is recorded here. It does not "
						+ "un-pay the invoice, does not rewrite the receipt and does not move the tenant back to an "
						+ "earlier plan. Every refund that has not failed holds its amount against what can still be "
						+ "refunded, so a pending or unknown refund cannot be refunded a second time.")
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
	static RouteParameters parameters(String tenantId, String invoiceId) {
		return new RouteParameters(new RouteParam("id", tenantId), new RouteParam("invoiceId", invoiceId));
	}
}

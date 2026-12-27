package com.holonplatform.multitenant.admin.console.internal;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.admin.console.InvoiceLineSummary;
import com.holonplatform.multitenant.admin.console.InvoiceSummary;
import com.holonplatform.multitenant.admin.console.PaymentAttemptSummary;
import com.holonplatform.multitenant.admin.console.PaymentProfileSummary;
import com.holonplatform.multitenant.admin.console.PaymentReceiptSummary;
import com.holonplatform.multitenant.admin.console.PlanChangePreview;
import com.holonplatform.multitenant.admin.console.PlanUpgradeSummary;
import com.holonplatform.multitenant.admin.console.UpgradeCheckoutOutcome;
import com.holonplatform.multitenant.admin.console.UpgradePreview;
import com.holonplatform.multitenant.billing.Invoice;
import com.holonplatform.multitenant.billing.InvoiceLineItem;
import com.holonplatform.multitenant.billing.PaymentProfile;
import com.holonplatform.multitenant.billing.PaymentReceipt;
import com.holonplatform.multitenant.billing.PlanUpgrade;
import com.holonplatform.multitenant.billing.checkout.PlanUpgradeCheckoutService;
import com.holonplatform.multitenant.billing.checkout.UpgradeQuote;
import com.holonplatform.multitenant.billing.internal.InvoiceLineItemDatastoreHelper;
import com.holonplatform.multitenant.billing.payment.PaymentAttemptResult;
import com.holonplatform.multitenant.billing.payment.PaymentCollectionService;
import com.holonplatform.multitenant.billing.proration.ProrationResult;
import com.holonplatform.multitenant.billing.receipt.PaymentReceiptService;
import com.holonplatform.multitenant.permissions.SystemPermissionContext;

/**
 * Billing-backed {@link UpgradeCheckoutSupport}.
 *
 * <h2>Why the writes run as a system call</h2>
 * <p>Starting a checkout and paying an invoice carry
 * {@code @RequiresPermission({"BILLING_MANAGE", "ADMIN"})}, which is answered from the tenant's own
 * permission set. An operator has no tenant-bound permissions - they act on the control plane - so
 * the call would always be denied. The console has already authorized the operator through the
 * console authorizer, and enters {@link SystemPermissionContext} explicitly for this one call,
 * which lasts exactly as long as the call. Reads carry no such guard and are called directly.
 *
 * <h2>What paying does and does not do here</h2>
 * <p>{@link #pay(String, String)} only charges and settles the invoice. The plan change and the
 * receipt are the platform's own reaction to the settled invoice, so the console never switches a
 * plan itself: it asks for the receipt afterwards, and an upgrade the platform could not apply
 * stays visible as pending.
 */
class BillingUpgradeCheckoutSupport implements UpgradeCheckoutSupport {

	private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'",
			Locale.ROOT);

	private final PlanUpgradeCheckoutService checkoutService;
	/** Null when no payment collection service is configured: paying then has nothing to charge with. */
	private final PaymentCollectionService paymentCollection;
	private final PaymentReceiptService receiptService;
	private final InvoiceLineItemDatastoreHelper lineItemHelper;

	BillingUpgradeCheckoutSupport(PlanUpgradeCheckoutService checkoutService,
			PaymentCollectionService paymentCollection, PaymentReceiptService receiptService,
			InvoiceLineItemDatastoreHelper lineItemHelper) {
		this.checkoutService = Objects.requireNonNull(checkoutService, "checkoutService must not be null");
		this.paymentCollection = paymentCollection;
		this.receiptService = Objects.requireNonNull(receiptService, "receiptService must not be null");
		this.lineItemHelper = Objects.requireNonNull(lineItemHelper, "lineItemHelper must not be null");
	}

	@Override
	public boolean available() {
		return checkoutService != null && receiptService != null;
	}

	@Override
	public Optional<UpgradePreview> preview(String tenantId, TenantPlan newPlan) {
		return checkoutService.quote(tenantId, newPlan).map(BillingUpgradeCheckoutSupport::preview);
	}

	@Override
	public UpgradeCheckoutOutcome start(String tenantId, TenantPlan newPlan) {
		PlanUpgradeCheckoutService.UpgradeCheckout checkout = SystemPermissionContext
				.callAsSystem(() -> checkoutService.start(tenantId, newPlan));
		return new UpgradeCheckoutOutcome(summary(checkout.upgrade()), summary(checkout.invoice()),
				proration(checkout.proration(), checkout.upgrade().status().name()));
	}

	@Override
	public Optional<PlanUpgradeSummary> pendingUpgrade(String tenantId) {
		return checkoutService.pendingUpgrade(tenantId).map(BillingUpgradeCheckoutSupport::summary);
	}

	@Override
	public boolean paymentGatewayConfigured() {
		return paymentCollection != null && paymentCollection.isPaymentGatewayConfigured();
	}

	@Override
	public Optional<PaymentProfileSummary> paymentProfile(String tenantId) {
		if (paymentCollection == null) {
			return Optional.empty();
		}
		return paymentCollection.findProfile(tenantId).map(BillingUpgradeCheckoutSupport::summary);
	}

	@Override
	public PaymentAttemptSummary pay(String tenantId, String invoiceId) {
		if (paymentCollection == null) {
			return new PaymentAttemptSummary("NOT_CONFIGURED", invoiceId, null,
					"No payment collection service is configured, so nothing can be charged");
		}
		PaymentAttemptResult result = SystemPermissionContext
				.callAsSystem(() -> paymentCollection.payInvoice(tenantId, invoiceId, null));
		return new PaymentAttemptSummary(result.outcome().name(), result.invoiceId(), result.providerChargeRef(),
				result.message());
	}

	@Override
	public Optional<PaymentReceiptSummary> receipt(String tenantId, String invoiceId) {
		return receiptService.findByInvoiceId(tenantId, invoiceId).map(BillingUpgradeCheckoutSupport::summary);
	}

	@Override
	public List<InvoiceLineSummary> invoiceLines(String tenantId, String invoiceId) {
		return lineItemHelper.findByInvoiceId(tenantId, invoiceId).stream()
				.map(BillingUpgradeCheckoutSupport::summary).toList();
	}

	@Override
	public ReceiptDocument receiptDocument(String tenantId, String invoiceId) {
		PaymentReceiptSummary receipt = receipt(tenantId, invoiceId)
				.orElseThrow(() -> new IllegalStateException("No receipt was issued for invoice '" + invoiceId + "'"));
		List<InvoiceLineSummary> lines = invoiceLines(tenantId, invoiceId);
		String html = document(receipt, lines);
		return new ReceiptDocument(receipt.receiptId() + ".html", "text/html; charset=UTF-8",
				html.getBytes(StandardCharsets.UTF_8));
	}

	// ── translation ────────────────────────────────────────────────────────────

	private static UpgradePreview preview(UpgradeQuote quote) {
		return new UpgradePreview(proration(quote), quote.payable(), quote.refusal());
	}

	private static PlanChangePreview proration(UpgradeQuote quote) {
		return new PlanChangePreview(quote.tenantId(), quote.fromPlan(), quote.toPlan(), quote.subscriptionStatus(),
				quote.periodStart(), quote.periodEnd(), quote.effectiveAt(), quote.oldPrice(), quote.newPrice(),
				quote.credit(), quote.charge(), quote.netDue(), quote.currency());
	}

	private static PlanChangePreview proration(ProrationResult proration, String subscriptionStatus) {
		return new PlanChangePreview(proration.tenantId(), proration.fromPlan(), proration.toPlan(),
				subscriptionStatus, proration.periodStart(), proration.periodEnd(), proration.effectiveAt(),
				proration.oldPlanPrice(), proration.newPlanPrice(), proration.creditAmount(),
				proration.chargeAmount(), proration.netDue(), proration.currency());
	}

	private static PlanUpgradeSummary summary(PlanUpgrade upgrade) {
		return new PlanUpgradeSummary(upgrade.invoiceId(), upgrade.tenantId(), upgrade.fromPlan(), upgrade.toPlan(),
				upgrade.status().name(), upgrade.netDue(), upgrade.currency(), upgrade.createdAt(),
				upgrade.appliedAt());
	}

	private static InvoiceSummary summary(Invoice invoice) {
		return new InvoiceSummary(invoice.invoiceId(), invoice.tenantId(), invoice.amountDue(), invoice.currency(),
				invoice.status() == null ? null : invoice.status().name(), invoice.issuedAt(), invoice.paidAt(),
				invoice.externalRef());
	}

	private static PaymentProfileSummary summary(PaymentProfile profile) {
		return new PaymentProfileSummary(profile.tenantId(), profile.providerId(), profile.customerRef(),
				profile.paymentMethodRef(), profile.methodType() == null ? null : profile.methodType().name(),
				profile.last4(), profile.expMonth(), profile.expYear(), profile.updatedAt());
	}

	private static PaymentReceiptSummary summary(PaymentReceipt receipt) {
		return new PaymentReceiptSummary(receipt.receiptId(), receipt.tenantId(), receipt.invoiceId(),
				receipt.amount(), receipt.currency(), receipt.paidAt(), receipt.issuedAt(), receipt.providerId(),
				receipt.providerChargeRef(), receipt.description());
	}

	private static InvoiceLineSummary summary(InvoiceLineItem line) {
		return new InvoiceLineSummary(line.lineItemId(), line.invoiceId(), line.lineNumber(), line.description(),
				line.quantity(), line.unitPrice(), line.amount(), line.taxAmount(), line.currency());
	}

	// ── the printable document ─────────────────────────────────────────────────

	/**
	 * A standalone HTML receipt: no stylesheet of the application, no scripts, and a print
	 * stylesheet, so the file prints as the receipt from any browser. Every value taken from the
	 * database is escaped - a tenant id, an invoice id or a description is data, not markup.
	 */
	private static String document(PaymentReceiptSummary receipt, List<InvoiceLineSummary> lines) {
		StringBuilder html = new StringBuilder(2048);
		html.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n")
				.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n")
				.append("<title>Receipt ").append(escape(receipt.receiptId())).append("</title>\n")
				.append("<style>")
				.append("body{font-family:system-ui,-apple-system,'Segoe UI',sans-serif;color:#111;margin:0;padding:24px;}")
				.append("main{max-width:720px;margin:0 auto;}")
				.append("h1{font-size:20px;margin:0 0 4px;}")
				.append(".muted{color:#555;font-size:13px;}")
				.append("dl{display:grid;grid-template-columns:max-content 1fr;gap:6px 16px;margin:20px 0;}")
				.append("dt{color:#555;}dd{margin:0;}")
				.append("table{width:100%;border-collapse:collapse;margin-top:8px;font-size:14px;}")
				.append("th,td{text-align:left;padding:6px 8px;border-bottom:1px solid #ddd;}")
				.append("th:last-child,td:last-child{text-align:right;}")
				.append("tfoot td{font-weight:600;border-bottom:none;}")
				.append("@media print{body{padding:0;}}")
				.append("</style>\n</head>\n<body>\n<main>\n")
				.append("<h1>Payment receipt</h1>\n")
				.append("<p class=\"muted\">").append(escape(receipt.receiptId())).append("</p>\n<dl>\n");
		row(html, "Tenant", receipt.tenantId());
		row(html, "Invoice", receipt.invoiceId());
		row(html, "Paid at", when(receipt.paidAt()));
		row(html, "Receipt issued", when(receipt.issuedAt()));
		row(html, "Provider", receipt.providerId() == null ? "—" : receipt.providerId());
		row(html, "Provider charge", receipt.providerChargeRef() == null ? "—" : receipt.providerChargeRef());
		row(html, "For", receipt.description());
		html.append("</dl>\n");
		if (!lines.isEmpty()) {
			html.append("<table>\n<thead><tr><th>#</th><th>Description</th><th>Amount</th></tr></thead>\n<tbody>\n");
			for (InvoiceLineSummary line : lines) {
				html.append("<tr><td>").append(line.lineNumber()).append("</td><td>")
						.append(escape(line.description())).append("</td><td>")
						.append(escape(money(line.amount(), line.currency()))).append("</td></tr>\n");
			}
			html.append("</tbody>\n<tfoot><tr><td colspan=\"2\">Total paid</td><td>")
					.append(escape(money(receipt.amount(), receipt.currency()))).append("</td></tr></tfoot>\n")
					.append("</table>\n");
		} else {
			html.append("<p>Total paid: <strong>").append(escape(money(receipt.amount(), receipt.currency())))
					.append("</strong></p>\n");
		}
		html.append("<p class=\"muted\">This receipt records a payment the platform verified. It is stored once ")
				.append("and never changed.</p>\n</main>\n</body>\n</html>\n");
		return html.toString();
	}

	private static void row(StringBuilder html, String label, String value) {
		html.append("<dt>").append(escape(label)).append("</dt><dd>").append(escape(value == null ? "—" : value))
				.append("</dd>\n");
	}

	private static String when(java.time.Instant instant) {
		return instant == null ? "—" : WHEN.format(instant.atOffset(ZoneOffset.UTC));
	}

	private static String money(BigDecimal amount, String currency) {
		if (amount == null) {
			return "—";
		}
		return amount.toPlainString() + " " + (currency == null ? "" : currency);
	}

	private static String escape(String value) {
		if (value == null) {
			return "";
		}
		StringBuilder out = new StringBuilder(value.length() + 16);
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			switch (c) {
				case '&' -> out.append("&amp;");
				case '<' -> out.append("&lt;");
				case '>' -> out.append("&gt;");
				case '"' -> out.append("&quot;");
				case '\'' -> out.append("&#39;");
				default -> out.append(c);
			}
		}
		return out.toString();
	}
}

package com.holonplatform.multitenant.admin.console.ui;

import static com.holonplatform.multitenant.admin.console.ui.TenantsListView.display;

import java.util.Optional;
import java.util.function.Consumer;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.admin.console.InvoiceSummary;
import com.holonplatform.multitenant.admin.console.PaymentAttemptSummary;
import com.holonplatform.multitenant.admin.console.PaymentProfileSummary;
import com.holonplatform.multitenant.admin.console.TenantConsoleService;
import com.holonplatform.vaadin.flow.util.LucideIcon;
import com.iyensoft.vaadin.flow.components.Alert;
import com.iyensoft.vaadin.flow.components.AlertDialog;
import com.iyensoft.vaadin.flow.components.Components;
import com.iyensoft.vaadin.flow.components.KeyValueList;
import com.iyensoft.vaadin.flow.components.utils.UIUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Paying one invoice with the tenant's default payment method.
 *
 * <p>The dialog shows what will be charged and with which method before the confirm button does
 * anything, and it can only be confirmed when the platform can actually charge: a configured
 * gateway and an attached payment method. A refusal from the gateway - a decline, a pending charge,
 * an unknown response, a verification failure - leaves the dialog open with the platform's own
 * words, because nothing was paid.
 *
 * <p>What a successful payment triggers is the platform's, not the console's: the plan upgrade the
 * invoice carries is applied and the receipt is issued by the platform's own reaction to the
 * settled invoice.
 */
final class PayInvoiceDialog {

	private static final Logger log = LoggerFactory.getLogger(PayInvoiceDialog.class);

	private PayInvoiceDialog() {
	}

	static void open(TenantDetails tenant, InvoiceSummary invoice, TenantConsoleService service,
			Consumer<PaymentAttemptSummary> onPaid) {
		boolean gateway = service.paymentGatewayConfigured();
		Optional<PaymentProfileSummary> profile = service.paymentProfile(tenant.getTenantId());
		boolean method = profile.isPresent() && profile.get().hasMethod();

		KeyValueList facts = Components.keyValueList().asFields()
				.addItem("Invoice", invoice.invoiceId())
				.addItem("Amount", UIUtils.formatMoney(invoice.amountDue(), invoice.currency()))
				.addItem("Issued", Timestamps.when(invoice.issuedAt()))
				.addItem("Payment method", profile.map(PaymentProfileSummary::getMethodLabel).orElse("—"));

		AlertDialog dialog = Components.alertDialog()
				.title("Pay invoice " + invoice.invoiceId())
				.description("The amount is charged to the payment method of " + display(tenant) + ".")
				.headerIcon(LucideIcon.CREDIT_CARD.create())
				.size(AlertDialog.Size.MD)
				.footerBackground(true)
				.fullScreenOnMobile(true)
				.bodyContent(facts, state(gateway, method))
				.cancelText("Cancel")
				.confirmText("Pay " + UIUtils.formatMoney(invoice.amountDue(), invoice.currency()))
				.alertRole(false)
				.onConfirm(() -> {
					PaymentAttemptSummary attempt;
					try {
						attempt = service.payInvoice(tenant.getTenantId(), invoice.invoiceId());
					} catch (RuntimeException e) {
						log.warn("Paying invoice '{}' of tenant '{}' failed", invoice.invoiceId(),
								tenant.getTenantId(), e);
						TenantsListView.problem(TenantsListView.message(e));
						return false;
					}
					if (!attempt.isPaid()) {
						// Nothing was paid: the invoice stays open and the operator can read why.
						TenantsListView.problem(attempt.outcome() + ": " + attempt.message());
						return false;
					}
					onPaid.accept(attempt);
					return true;
				})
				.build();
		dialog.getActionButton().setEnabled(gateway && method);
		dialog.open();
	}

	/** Why the confirm button is disabled, said in the dialog rather than left to be guessed. */
	private static com.vaadin.flow.component.Component state(boolean gateway, boolean method) {
		if (!gateway) {
			return Components.alert(Alert.Variant.WARNING)
					.icon(LucideIcon.TRIANGLE_ALERT.create())
					.title("No payment gateway is configured")
					.description("This deployment registers no PaymentGateway, so nothing can be charged and no "
							+ "invoice can be marked paid from here. An application supplies its own gateway bean; "
							+ "the in-memory sandbox can be enabled for development only.")
					.build();
		}
		if (!method) {
			return Components.alert(Alert.Variant.WARNING)
					.icon(LucideIcon.TRIANGLE_ALERT.create())
					.title("No payment method is attached")
					.description("The tenant has no payment method on its profile, so a charge would be refused. "
							+ "Attach one before paying.")
					.build();
		}
		return Components.alert(Alert.Variant.INFO)
				.icon(LucideIcon.INFO.create())
				.title("What happens when the charge succeeds")
				.description("The invoice is marked paid only when the gateway confirms a charge whose amount, "
						+ "currency and reference match the invoice. Then the platform applies any plan upgrade this "
						+ "invoice carries, switches the plan and its quotas, and issues the receipt.")
				.build();
	}
}

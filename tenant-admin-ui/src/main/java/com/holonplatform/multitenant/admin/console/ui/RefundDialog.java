package com.holonplatform.multitenant.admin.console.ui;

import static com.holonplatform.multitenant.admin.console.ui.TenantsListView.display;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.admin.console.InvoiceSummary;
import com.holonplatform.multitenant.admin.console.PaymentRefundSummary;
import com.holonplatform.multitenant.admin.console.TenantConsoleService;
import com.holonplatform.vaadin.flow.components.Input;
import com.holonplatform.vaadin.flow.util.LucideIcon;
import com.iyensoft.vaadin.flow.components.Alert;
import com.iyensoft.vaadin.flow.components.AlertDialog;
import com.iyensoft.vaadin.flow.components.Components;
import com.iyensoft.vaadin.flow.components.KeyValueList;
import com.iyensoft.vaadin.flow.components.utils.UIUtils;
import com.vaadin.flow.component.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Refunding part or all of a settled invoice.
 *
 * <p>The dialog shows what was paid and what is still refundable before anything is written, and it
 * carries one request key for as long as it is open: a second click, or a click after the network
 * dropped the answer, replays the same refund instead of making a second one.
 *
 * <p>The amount is deliberately not checked against the refundable balance here. The platform owns
 * that rule and refuses in its own words - "exceeds what is still refundable" - which is what an
 * operator has to read; a console that quietly clamped the amount would hide the refusal.
 */
final class RefundDialog {

	private static final Logger log = LoggerFactory.getLogger(RefundDialog.class);

	private RefundDialog() {
	}

	static void open(TenantDetails tenant, InvoiceSummary invoice, TenantConsoleService service,
			Consumer<PaymentRefundSummary> onRefunded) {
		String tenantId = tenant.getTenantId();
		Optional<BigDecimal> refundable = service.refundableAmount(tenantId, invoice.invoiceId());
		// One key per dialog, generated before anything can be sent: the key is what turns a retried
		// click into a replay of this request rather than a second refund.
		String idempotencyKey = "console-" + UUID.randomUUID();

		Input<String> amount = Components.input.string()
				.label("Amount to refund (" + invoice.currency() + ")")
				.placeholder("0.00")
				.required()
				.fullWidth()
				.build();
		refundable.ifPresent(value -> amount.setValue(value.toPlainString()));

		Input<String> reason = Components.input.stringArea()
				.label("Why the refund is made")
				.helperText("Recorded with the refund; the provider is told the same sentence.")
				.fullWidth()
				.build();

		KeyValueList facts = Components.keyValueList().asFields()
				.addItem("Invoice", invoice.invoiceId())
				.addItem("Tenant", display(tenant))
				.addItem("Paid", UIUtils.formatMoney(invoice.amountDue(), invoice.currency()))
				.addItem("Still refundable",
						refundable.map(value -> UIUtils.formatMoney(value, invoice.currency())).orElse("—"))
				.addItem("Request key", idempotencyKey);

		List<Component> body = new ArrayList<>();
		body.add(facts);
		body.add(amount.getComponent());
		body.add(reason.getComponent());
		body.add(whatARefundDoes());
		if (refundable.isEmpty()) {
			body.add(nothingToRefund());
		}

		AlertDialog dialog = Components.alertDialog()
				.title("Refund invoice " + invoice.invoiceId())
				.description("The money goes back to the payment method that paid this invoice.")
				.headerIcon(LucideIcon.ROTATE_CCW.create())
				.size(AlertDialog.Size.MD)
				.footerBackground(true)
				.fullScreenOnMobile(true)
				.bodyContent(body.toArray(new Component[0]))
				.cancelText("Cancel")
				.confirmText("Refund")
				.alertRole(false)
				.onConfirm(() -> {
					BigDecimal value;
					try {
						value = parse(amount.getValue());
					} catch (IllegalArgumentException e) {
						// Nothing was sent: the operator can correct the amount and try again.
						TenantsListView.problem(e.getMessage());
						return false;
					}
					PaymentRefundSummary refund;
					try {
						refund = service.refundInvoice(tenantId, invoice.invoiceId(), value, reason.getValue(),
								idempotencyKey);
					} catch (RuntimeException e) {
						log.warn("Refunding invoice '{}' of tenant '{}' was refused", invoice.invoiceId(), tenantId, e);
						TenantsListView.problem(TenantsListView.message(e));
						return false;
					}
					onRefunded.accept(refund);
					return true;
				})
				.build();
		// A refund needs a provider charge to return the money from; without one the platform would
		// refuse, so the action is not offered and the reason is on the dialog.
		dialog.getActionButton().setEnabled(refundable.isPresent() && refundable.get().signum() > 0);
		dialog.open();
	}

	/** The amount as the platform will read it, or a sentence an operator can act on. */
	private static BigDecimal parse(String text) {
		if (text == null || text.isBlank()) {
			throw new IllegalArgumentException("Enter the amount to refund.");
		}
		BigDecimal value;
		try {
			value = new BigDecimal(text.trim());
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException("'" + text.trim() + "' is not an amount this console can read.");
		}
		if (value.signum() <= 0) {
			throw new IllegalArgumentException("A refund amount must be positive, but was " + value + ".");
		}
		if (value.scale() > 2) {
			throw new IllegalArgumentException("A refund amount carries at most two decimals, but was " + value + ".");
		}
		return value;
	}

	private static Component whatARefundDoes() {
		return Components.alert(Alert.Variant.INFO)
				.icon(LucideIcon.INFO.create())
				.title("What a refund does, and does not do")
				.description("The money is returned to the method that paid and the refund is recorded against the "
						+ "invoice. It does not un-pay the invoice, does not rewrite the receipt and does not move "
						+ "the tenant back to an earlier plan: those are separate decisions an operator takes "
						+ "explicitly.")
				.build();
	}

	private static Component nothingToRefund() {
		return Components.alert(Alert.Variant.WARNING)
				.icon(LucideIcon.TRIANGLE_ALERT.create())
				.title("This invoice cannot be refunded")
				.description("A refund needs the provider charge the money came from. An invoice that is not settled "
						+ "yet, or one settled outside the platform, has none - so the platform refuses rather than "
						+ "guessing.")
				.build();
	}
}

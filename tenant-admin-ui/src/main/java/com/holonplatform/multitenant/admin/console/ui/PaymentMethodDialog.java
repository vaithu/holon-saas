package com.holonplatform.multitenant.admin.console.ui;

import static com.holonplatform.multitenant.admin.console.ui.TenantsListView.display;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.admin.console.PaymentMethodForm;
import com.holonplatform.multitenant.admin.console.PaymentProfileSummary;
import com.holonplatform.multitenant.admin.console.TenantConsoleService;
import com.holonplatform.vaadin.flow.components.Input;
import com.holonplatform.vaadin.flow.components.SingleSelect;
import com.holonplatform.vaadin.flow.util.LucideIcon;
import com.iyensoft.vaadin.flow.components.Alert;
import com.iyensoft.vaadin.flow.components.AlertDialog;
import com.iyensoft.vaadin.flow.components.Components;
import com.iyensoft.vaadin.flow.components.KeyValueList;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.data.provider.ListDataProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Attaching a payment method to a tenant's provider customer.
 *
 * <p>The operator pastes the token a client-side tokenizer produced. This console never sees card
 * data, and the platform stores only the provider's own references: the last four digits and the
 * expiry are what the provider returned with the token, shown so an operator can recognise the
 * method later.
 *
 * <p>A payment method is attached to a provider customer, so a tenant without one is told to create
 * it first rather than being offered a form that would be refused.
 */
final class PaymentMethodDialog {

	private static final Logger log = LoggerFactory.getLogger(PaymentMethodDialog.class);

	/** The method types the platform knows, by the names it uses. */
	private static final List<String> TYPES = List.of("CARD", "BANK_ACCOUNT", "OTHER");

	private PaymentMethodDialog() {
	}

	static void open(TenantDetails tenant, TenantConsoleService service,
			Consumer<PaymentProfileSummary> onAttached) {
		String tenantId = tenant.getTenantId();
		Optional<PaymentProfileSummary> profile = service.paymentProfile(tenantId);
		boolean gateway = service.paymentGatewayConfigured();

		Input<String> token = Components.input.string()
				.label("Provider token")
				.placeholder("tok_…")
				.required()
				.fullWidth()
				.build();
		SingleSelect<String> type = Components.input.singleSimpleSelect(String.class)
				.label("Method type")
				.dataSource(new ListDataProvider<>(TYPES))
				.itemLabelGenerator(PaymentMethodDialog::typeLabel)
				.fullWidth()
				.build();
		type.setValue("CARD");
		Input<String> last4 = Components.input.string()
				.label("Last four digits")
				.placeholder("4242")
				.fullWidth()
				.build();
		Input<Integer> expMonth = Components.input.number(Integer.class)
				.label("Expiry month")
				.fullWidth()
				.build();
		Input<Integer> expYear = Components.input.number(Integer.class)
				.label("Expiry year")
				.fullWidth()
				.build();

		KeyValueList facts = Components.keyValueList().asFields()
				.addItem("Tenant", display(tenant))
				.addItem("Provider", profile.map(PaymentProfileSummary::providerId).orElse("—"))
				.addItem("Current method", profile.map(PaymentProfileSummary::getMethodLabel).orElse("—"));

		List<Component> body = new ArrayList<>();
		body.add(facts);
		body.add(token.getComponent());
		body.add(type.getComponent());
		body.add(last4.getComponent());
		body.add(expMonth.getComponent());
		body.add(expYear.getComponent());
		body.add(whereTheTokenComesFrom());
		if (!gateway) {
			body.add(Components.alert(Alert.Variant.WARNING)
					.icon(LucideIcon.TRIANGLE_ALERT.create())
					.title("No payment gateway is configured")
					.description("This deployment registers no PaymentGateway, so there is no provider to attach a "
							+ "method to. An application supplies its own gateway bean.")
					.build());
		} else if (profile.isEmpty()) {
			body.add(Components.alert(Alert.Variant.WARNING)
					.icon(LucideIcon.TRIANGLE_ALERT.create())
					.title("This tenant has no provider customer yet")
					.description("A payment method is attached to a provider customer, so the customer has to be "
							+ "created first. Use \"Create billing customer\" on the payment method panel, then attach "
							+ "the method.")
					.build());
		}

		AlertDialog dialog = Components.alertDialog()
				.title("Attach a payment method")
				.description("Invoices are charged to the method attached here.")
				.headerIcon(LucideIcon.CREDIT_CARD.create())
				.size(AlertDialog.Size.MD)
				.footerBackground(true)
				.fullScreenOnMobile(true)
				.bodyContent(body.toArray(new Component[0]))
				.cancelText("Cancel")
				.confirmText("Attach method")
				.alertRole(false)
				.onConfirm(() -> {
					String value = token.getValue();
					if (value == null || value.isBlank()) {
						TenantsListView.problem("A payment method needs the provider token a tokenizer produced.");
						return false;
					}
					PaymentProfileSummary attached;
					try {
						attached = service.attachPaymentMethod(tenantId, new PaymentMethodForm(value.trim(),
								type.getValue(), blankToNull(last4.getValue()), expMonth.getValue(),
								expYear.getValue()));
					} catch (RuntimeException e) {
						log.warn("Attaching a payment method to tenant '{}' was refused", tenantId, e);
						TenantsListView.problem(TenantsListView.message(e));
						return false;
					}
					onAttached.accept(attached);
					return true;
				})
				.build();
		dialog.getActionButton().setEnabled(gateway && profile.isPresent());
		dialog.open();
	}

	private static Component whereTheTokenComesFrom() {
		return Components.alert(Alert.Variant.INFO)
				.icon(LucideIcon.INFO.create())
				.title("Where this token comes from")
				.description("The token is what a client-side tokenizer produced from the customer's card or bank "
						+ "details. This console never sees the card data, and the platform stores only the "
						+ "provider's own references. The last four digits and the expiry are what the provider "
						+ "returned with the token, kept so an operator can recognise the method.")
				.build();
	}

	private static String typeLabel(String type) {
		if (type == null) {
			return "—";
		}
		return switch (type) {
			case "CARD" -> "Card";
			case "BANK_ACCOUNT" -> "Bank account";
			default -> "Other";
		};
	}

	private static String blankToNull(String value) {
		return value == null || value.isBlank() ? null : value.trim();
	}
}

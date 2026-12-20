package com.holonplatform.multitenant.admin.console.ui;

import static com.holonplatform.multitenant.admin.console.ui.TenantsListView.display;

import java.util.function.Consumer;

import com.holonplatform.multitenant.TenantDetails;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.textfield.TextField;

/**
 * The two suspensions an operator can ask for, each with the reason the platform records.
 *
 * <p>They are not the same decision. A suspension blocks access and can be undone; an offboarding
 * suspension is the first step of a termination and cannot. The dialog says which one it is, and
 * requires a reason for both.
 */
final class SuspendTenantDialog {

	private SuspendTenantDialog() {
	}

	/** A reversible suspension: the reason is recorded on the tenant and cleared on activation. */
	static void open(TenantDetails tenant, Consumer<String> onConfirm) {
		open("Suspend " + display(tenant) + "?",
				"The tenant's users lose access at once and its data is kept. The reason is recorded on the "
						+ "tenant and cleared when it is activated again. To suspend a tenant for offboarding, "
						+ "which cannot be undone, use Begin offboarding instead.",
				"Suspend", tenant, onConfirm);
	}

	/** An offboarding suspension: access is blocked and termination is the only way forward. */
	static void openOffboarding(TenantDetails tenant, Consumer<String> onConfirm) {
		open("Begin offboarding of " + display(tenant) + "?",
				"Access is blocked at once and the tenant's data is kept until it is terminated. An "
						+ "offboarding suspension cannot be undone: the only way forward from here is "
						+ "termination, which exports the data first.",
				"Begin offboarding", tenant, onConfirm);
	}

	private static void open(String title, String explanation, String confirmLabel, TenantDetails tenant,
			Consumer<String> onConfirm) {
		Dialog dialog = new Dialog();
		dialog.setHeaderTitle(title);

		TextField reason = new TextField("Reason");
		reason.setRequiredIndicatorVisible(true);
		reason.setWidthFull();

		Button confirm = new Button(confirmLabel, event -> {
			dialog.close();
			onConfirm.accept(reason.getValue());
		});
		confirm.addThemeVariants(ButtonVariant.PRIMARY);
		confirm.setEnabled(false);
		reason.addValueChangeListener(event -> confirm.setEnabled(!event.getValue().isBlank()));

		dialog.add(new Paragraph(explanation), reason);
		dialog.getFooter().add(new Button("Cancel", event -> dialog.close()), confirm);
		dialog.open();
	}
}

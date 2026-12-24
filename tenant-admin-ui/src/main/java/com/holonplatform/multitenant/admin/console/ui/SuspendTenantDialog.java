package com.holonplatform.multitenant.admin.console.ui;

import static com.holonplatform.multitenant.admin.console.ui.TenantsListView.display;

import java.util.function.Consumer;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.vaadin.flow.components.Input;
import com.holonplatform.vaadin.flow.util.LucideIcon;
import com.iyensoft.vaadin.flow.components.Alert;
import com.iyensoft.vaadin.flow.components.AlertDialog;
import com.iyensoft.vaadin.flow.components.Components;

/**
 * The two suspensions an operator can ask for, each with the reason the platform records.
 *
 * <p>They are not the same decision. A suspension blocks access and can be undone; an offboarding
 * suspension is the first step of a termination and cannot. The dialog says which one it is, asks
 * for the reason both record, and keeps its action disabled until a reason is written.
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
				"Suspend", Alert.Variant.WARNING, tenant, onConfirm);
	}

	/** An offboarding suspension: access is blocked and termination is the only way forward. */
	static void openOffboarding(TenantDetails tenant, Consumer<String> onConfirm) {
		open("Begin offboarding of " + display(tenant) + "?",
				"Access is blocked at once and the tenant's data is kept until it is terminated. An "
						+ "offboarding suspension cannot be undone: the only way forward from here is "
						+ "termination, which exports the data first.",
				"Begin offboarding", Alert.Variant.DESTRUCTIVE, tenant, onConfirm);
	}

	private static void open(String title, String explanation, String confirmLabel, Alert.Variant variant,
			TenantDetails tenant, Consumer<String> onConfirm) {
		Input<String> reason = Components.input.string()
				.label("Reason")
				.required()
				.fullWidth()
				.build();

		AlertDialog dialog = Components.alertDialog()
				.title(title)
				.description(explanation)
				.headerIcon(LucideIcon.TRIANGLE_ALERT.create(), variant)
				.variant(variant)
				.bodyContent(reason.getComponent())
				.cancelText("Cancel")
				.confirmText(confirmLabel)
				.onConfirm(() -> onConfirm.accept(reason.getValue().trim()))
				.build();

		// The platform records the reason, so the action stays disabled until there is one.
		dialog.getActionButton().setEnabled(false);
		reason.addValueChangeListener(event -> dialog.getActionButton()
				.setEnabled(event.getValue() != null && !event.getValue().isBlank()));
		dialog.open();
	}
}

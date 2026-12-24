package com.holonplatform.multitenant.admin.console.ui;

import static com.holonplatform.multitenant.admin.console.ui.TenantsListView.display;

import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.admin.console.LifecycleDefaults;
import com.holonplatform.multitenant.admin.console.TenantConsoleService;
import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingRequest;
import com.holonplatform.multitenant.lifecycle.DataDisposition;
import com.holonplatform.multitenant.lifecycle.ExportFormat;
import com.holonplatform.vaadin.flow.components.Input;
import com.holonplatform.vaadin.flow.components.SingleSelect;
import com.holonplatform.vaadin.flow.util.LucideIcon;
import com.iyensoft.vaadin.flow.components.Alert;
import com.iyensoft.vaadin.flow.components.AlertDialog;
import com.iyensoft.vaadin.flow.components.Components;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.data.provider.ListDataProvider;

/**
 * Termination, as a decision an operator has to make deliberately.
 *
 * <p>Termination is a workflow, not a click: the platform exports the tenant's data, marks the
 * tenant terminated with a tombstone, and only then applies the data disposition once the retention
 * window has passed. The dialog therefore asks for the reason, the disposition, the retention and
 * the export format, states where the export ends up, and requires the tenant id to be typed.
 *
 * <p>It does not block on a missing export hand-off: the platform writes the export to a server
 * directory either way, and refusing to terminate would leave an operator with no way to proceed.
 * The dialog says so instead.
 */
final class TerminateTenantDialog {

	private TerminateTenantDialog() {
	}

	static void open(TenantDetails tenant, TenantConsoleService service, Consumer<TenantOffboardingRequest> onConfirm) {
		LifecycleDefaults defaults = service.lifecycleDefaults();

		Input<String> reason = Components.input.stringArea()
				.label("Reason")
				.required()
				.fullWidth()
				.build();

		SingleSelect<DataDisposition> disposition = Components.input.singleSimpleSelect(DataDisposition.class)
				.label("Data disposition")
				.dataSource(new ListDataProvider<>(List.of(DataDisposition.values())))
				.itemLabelGenerator(TenantsListView::label)
				.fullWidth()
				.build();
		disposition.setValue(defaults.disposition());

		Input<Integer> retention = Components.input.number(Integer.class)
				.label("Retention (days)")
				.fullWidth()
				.build();
		retention.setValue((int) defaults.retention().toDays());

		SingleSelect<ExportFormat> format = Components.input.singleSimpleSelect(ExportFormat.class)
				.label("Export format")
				.dataSource(new ListDataProvider<>(List.of(ExportFormat.values())))
				.itemLabelGenerator(TenantsListView::label)
				.fullWidth()
				.build();
		format.setValue(defaults.exportFormat());

		Input<String> confirmation = Components.input.string()
				.label("Type " + tenant.getTenantId() + " to confirm")
				.fullWidth()
				.build();

		AlertDialog dialog = Components.alertDialog()
				.title("Terminate " + display(tenant))
				.description("Termination cannot be undone: the tenant is tombstoned and its id can never be "
						+ "used again. Its data is exported first; once the retention window has passed, the "
						+ "data is deleted or anonymised as chosen below.")
				.headerIcon(LucideIcon.TRIANGLE_ALERT.create(), Alert.Variant.DESTRUCTIVE)
				.variant(Alert.Variant.DESTRUCTIVE)
				.size(AlertDialog.Size.XL)
				.footerBackground(true)
				.fullScreenOnMobile(true)
				.bodyContent(body(service, defaults, reason, disposition, retention, format, confirmation))
				.cancelText("Cancel")
				.confirmText("Terminate")
				.onConfirm(() -> onConfirm.accept(TenantOffboardingRequest.builder(tenant.getTenantId())
						.reason(reason.getValue() == null ? "" : reason.getValue().trim())
						.disposition(disposition.getValue())
						.retention(retention.getValue() == null ? null : Duration.ofDays(retention.getValue()))
						.exportFormat(format.getValue())
						.build()))
				.build();

		// The decision is complete only when the reason is written and the tenant id was typed.
		dialog.getActionButton().setEnabled(false);
		Runnable revalidate = () -> dialog.getActionButton().setEnabled(!TenantsListView.blank(reason.getValue())
				&& tenant.getTenantId().equals(confirmation.getValue() == null ? "" : confirmation.getValue().trim()));
		reason.addValueChangeListener(event -> revalidate.run());
		confirmation.addValueChangeListener(event -> revalidate.run());
		dialog.open();
	}

	/** The fields, and - when the application cannot hand the export over - where it ends up. */
	private static Component body(TenantConsoleService service, LifecycleDefaults defaults, Input<String> reason,
			SingleSelect<DataDisposition> disposition, Input<Integer> retention, SingleSelect<ExportFormat> format,
			Input<String> confirmation) {
		Component fields = Components.layout(reason.getComponent(), disposition.getComponent(),
				retention.getComponent(), format.getComponent(), confirmation.getComponent())
				.vertical().spacing().fullWidth().build();

		if (service.exportHandOffAvailable()) {
			return fields;
		}
		Component handOff = Components.alert(Alert.Variant.INFO)
				.icon(LucideIcon.INFO.create())
				.title("The export stays on the server")
				.description("It is written to " + defaults.exportDirectory() + ". This application has no download "
						+ "hand-off, so it has to be collected there.")
				.build();
		return Components.layout(handOff, fields).vertical().spacing().fullWidth().build();
	}
}

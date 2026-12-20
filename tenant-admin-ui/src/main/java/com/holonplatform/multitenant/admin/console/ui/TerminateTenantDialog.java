package com.holonplatform.multitenant.admin.console.ui;

import static com.holonplatform.multitenant.admin.console.ui.TenantsListView.display;

import java.time.Duration;
import java.util.function.Consumer;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.admin.console.LifecycleDefaults;
import com.holonplatform.multitenant.admin.console.TenantConsoleService;
import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingRequest;
import com.holonplatform.multitenant.lifecycle.DataDisposition;
import com.holonplatform.multitenant.lifecycle.ExportFormat;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.select.Select;
import com.vaadin.flow.component.textfield.IntegerField;
import com.vaadin.flow.component.textfield.TextArea;
import com.vaadin.flow.component.textfield.TextField;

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

		Dialog dialog = new Dialog();
		dialog.setHeaderTitle("Terminate " + display(tenant));

		TextArea reason = new TextArea("Reason");
		reason.setRequiredIndicatorVisible(true);
		reason.setWidthFull();

		Select<DataDisposition> disposition = new Select<>();
		disposition.setLabel("Data disposition");
		disposition.setItems(DataDisposition.values());
		disposition.setValue(defaults.disposition());

		IntegerField retention = new IntegerField("Retention (days)");
		retention.setMin(0);
		retention.setStepButtonsVisible(true);
		retention.setValue((int) defaults.retention().toDays());

		Select<ExportFormat> format = new Select<>();
		format.setLabel("Export format");
		format.setItems(ExportFormat.values());
		format.setValue(defaults.exportFormat());

		TextField confirmation = new TextField("Type " + tenant.getTenantId() + " to confirm");
		confirmation.setWidthFull();

		Paragraph consequences = new Paragraph("Termination cannot be undone: the tenant is tombstoned and its id can "
				+ "never be used again. Its data is exported first; once the retention window has passed, the "
				+ "data is deleted or anonymised as chosen above.");
		Paragraph handOff = new Paragraph(service.exportHandOffAvailable()
				? "The export can be downloaded from the tenant afterwards."
				: "The export is written to " + defaults.exportDirectory() + " on the server. This application has no "
						+ "download hand-off, so it has to be collected there.");

		Button confirm = new Button("Terminate", event -> {
			dialog.close();
			onConfirm.accept(TenantOffboardingRequest.builder(tenant.getTenantId())
					.reason(reason.getValue().trim())
					.disposition(disposition.getValue())
					.retention(retention.getValue() == null ? null : Duration.ofDays(retention.getValue()))
					.exportFormat(format.getValue())
					.build());
		});
		confirm.addThemeVariants(ButtonVariant.PRIMARY, ButtonVariant.ERROR);
		confirm.setEnabled(false);
		Runnable revalidate = () -> confirm.setEnabled(!reason.getValue().isBlank()
				&& tenant.getTenantId().equals(confirmation.getValue().trim()));
		reason.addValueChangeListener(event -> revalidate.run());
		confirmation.addValueChangeListener(event -> revalidate.run());

		dialog.add(consequences, handOff, reason, disposition, retention, format, confirmation);
		dialog.getFooter().add(new Button("Cancel", event -> dialog.close()), confirm);
		dialog.open();
	}
}

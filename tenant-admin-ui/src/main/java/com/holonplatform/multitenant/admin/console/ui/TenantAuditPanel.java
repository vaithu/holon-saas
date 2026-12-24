package com.holonplatform.multitenant.admin.console.ui;

import java.util.List;
import java.util.Optional;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.admin.console.AuditEntrySummary;
import com.holonplatform.multitenant.admin.console.AuditVerificationSummary;
import com.holonplatform.multitenant.admin.console.TenantConsoleService;
import com.holonplatform.vaadin.flow.components.support.ViewMode;
import com.iyensoft.vaadin.flow.components.Components;
import com.iyensoft.vaadin.flow.components.DetailList;
import com.iyensoft.vaadin.flow.components.KeyValueList;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.html.Anchor;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.select.Select;
import com.vaadin.flow.server.streams.DownloadHandler;

/**
 * The tenant's audit trail: the newest entries, narrowed by the one filter the audit module can
 * answer, the state of the tamper-evidence chain, and the export an auditor asks for.
 *
 * <p>Nothing here decides anything: every block is a service call that authorizes itself, and a
 * refusal is shown rather than swallowed. The trail is paged in the database, so the tab shows one
 * bounded page and says so - the export is what contains everything.
 *
 * <h2>Why one filter at a time</h2>
 * <p>The audit module narrows a trail by action or by severity, and counts a severity but not an
 * action. Offering both at once would show a page whose size nobody knows, so choosing one clears
 * the other and the service refuses the combination as well.
 */
final class TenantAuditPanel {

	/** The export formats the audit module writes. Kept as names so the console needs no audit types. */
	private static final List<String> FORMATS = List.of("JSONL", "CSV");

	private TenantAuditPanel() {
	}

	static Component of(TenantConsoleService service, TenantDetails tenant, int pageSize) {
		String tenantId = tenant.getTenantId();

		Select<String> severity = filter("Severity", "All severities", service.auditSeverities());
		Select<String> action = filter("Action", "All actions", service.auditActions());

		Paragraph note = new Paragraph();

		KeyValueList chain = Components.keyValueList().asFields();
		chain.addItem("Chain", "Not verified yet");

		Button verify = new Button("Verify chain", event -> verify(service, tenantId, chain));
		Button export = new Button("Export…", event -> export(service, tenantId));
		export.addThemeVariants(ButtonVariant.PRIMARY);
		// The actions fill their grid cell: a phone gets two full-height touch targets rather than
		// two buttons sized to their labels.
		verify.setWidthFull();
		export.setWidthFull();

		// The type witness matters: without it the row loader's parameter is inferred as Object.
		DetailList<TenantDetails, AuditEntrySummary> entries = Components
				.<TenantDetails, AuditEntrySummary>detailList("Audit trail", AuditEntrySummary.class,
						item -> load(service, item.getTenantId(), severity.getValue(), action.getValue(), pageSize))
				.column(AuditEntrySummary::createdAt, "When")
				.column(AuditEntrySummary::action, "Action")
				.column(AuditEntrySummary::actor, "Actor")
				.column(AuditEntrySummary::severity, "Severity")
				.column(AuditEntrySummary::description, "Description")
				.emptyState("No audit entries", "Nothing was recorded for this tenant.")
				.build();

		Runnable reload = () -> {
			note.setText(note(service, tenantId, severity.getValue(), action.getValue(), pageSize));
			entries.onItemSelected(tenant);
		};

		severity.addValueChangeListener(event -> {
			if (event.getValue() != null && action.getValue() != null) {
				// One filter at a time: the other one is cleared rather than combined with it.
				action.clear();
			}
			reload.run();
		});
		action.addValueChangeListener(event -> {
			if (event.getValue() != null && severity.getValue() != null) {
				severity.clear();
			}
			reload.run();
		});

		// A row is a twelve-column grid and a bare child takes one column, which is narrower than a
		// label: each control therefore declares its own span - half the width below the desktop
		// breakpoint, a quarter of it above.
		Div filters = Components.row()
				.add(Components.column().span(6).at(ViewMode.DESKTOP, 4).add(severity).build(),
						Components.column().span(6).at(ViewMode.DESKTOP, 4).add(action).build())
				.build();
		Div actions = Components.row()
				.add(Components.column().span(6).at(ViewMode.DESKTOP, 4).add(verify).build(),
						Components.column().span(6).at(ViewMode.DESKTOP, 4).add(export).build())
				.build();

		reload.run();

		return Components.column().add(filters, actions, note, chain, entries).build();
	}

	private static Select<String> filter(String label, String emptyCaption, List<String> items) {
		Select<String> select = new Select<>();
		select.setLabel(label);
		select.setItems(items);
		select.setEmptySelectionAllowed(true);
		select.setEmptySelectionCaption(emptyCaption);
		select.setWidthFull();
		return select;
	}

	/** One page of the filtered trail; a refusal is shown and the list is left empty. */
	private static List<AuditEntrySummary> load(TenantConsoleService service, String tenantId, String severity,
			String action, int pageSize) {
		try {
			return service.auditEntries(tenantId, severity, action, 0, pageSize);
		} catch (RuntimeException e) {
			Notification.show(TenantsListView.message(e), 8000, Notification.Position.MIDDLE);
			return List.of();
		}
	}

	/**
	 * What the page shows, stated honestly: a count when the audit module can count the filter, and
	 * "the export contains everything" when it cannot.
	 */
	private static String note(TenantConsoleService service, String tenantId, String severity, String action,
			int pageSize) {
		Optional<Long> total;
		try {
			total = service.auditEntryCount(tenantId, severity, action);
		} catch (RuntimeException e) {
			return TenantsListView.message(e);
		}
		String narrowed = action != null ? " for action " + action
				: severity != null ? " for severity " + severity : "";
		if (total.isEmpty()) {
			return "Showing the newest " + pageSize + " entries" + narrowed
					+ ". The audit module cannot count this filter, and the export contains the whole trail.";
		}
		long count = total.get();
		if (count > pageSize) {
			return "Showing the newest " + pageSize + " of " + count + " entries" + narrowed
					+ ". The export contains all of them.";
		}
		return count + (count == 1 ? " entry" : " entries") + narrowed + ".";
	}

	private static void verify(TenantConsoleService service, String tenantId, KeyValueList chain) {
		try {
			AuditVerificationSummary result = service.verifyAuditChain(tenantId);
			chain.clearItems();
			chain.addItem("Chain", result.valid() ? "Valid" : "Not valid");
			chain.addItem("Entries scanned", String.valueOf(result.entriesScanned()));
			chain.addItem("Hashed entries", String.valueOf(result.hashedEntries()));
			chain.addItem("Unhashed entries", String.valueOf(result.unhashedEntries()));
			if (!result.valid()) {
				chain.addItem("First broken entry", TenantsListView.text(result.firstInvalidEntryId()));
				chain.addItem("Why", TenantsListView.text(result.reason()));
			}
			chain.addItem("Chain starts at", TenantsListView.text(result.chainStartPreviousHash()));
		} catch (RuntimeException e) {
			Notification.show(TenantsListView.message(e), 8000, Notification.Position.MIDDLE);
		}
	}

	private static void export(TenantConsoleService service, String tenantId) {
		Dialog dialog = new Dialog();
		dialog.setHeaderTitle("Export the audit trail");

		Select<String> format = new Select<>();
		format.setLabel("Format");
		format.setItems(FORMATS);
		format.setValue(FORMATS.get(0));

		Paragraph note = new Paragraph("Every entry of the tenant is written, oldest first, with the hashes that "
				+ "let the archive be verified later.");

		Button confirm = new Button("Export", event -> {
			dialog.close();
			download(service, tenantId, format.getValue());
		});
		confirm.addThemeVariants(ButtonVariant.PRIMARY);

		dialog.add(note, format);
		dialog.getFooter().add(new Button("Cancel", event -> dialog.close()), confirm);
		dialog.open();
	}

	private static void download(TenantConsoleService service, String tenantId, String format) {
		Optional<DownloadHandler> resource;
		try {
			resource = service.auditExport(tenantId, format);
		} catch (RuntimeException e) {
			Notification.show(TenantsListView.message(e), 8000, Notification.Position.MIDDLE);
			return;
		}
		if (resource.isEmpty()) {
			Notification.show("The audit trail of this tenant cannot be exported", 8000, Notification.Position.MIDDLE);
			return;
		}
		Dialog dialog = new Dialog();
		dialog.setHeaderTitle("Audit trail of " + tenantId);
		dialog.add(new Anchor(resource.get(), "Download the export"));
		dialog.open();
	}
}

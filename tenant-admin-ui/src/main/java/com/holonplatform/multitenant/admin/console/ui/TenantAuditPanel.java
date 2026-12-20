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
 * The tenant's audit trail: the newest entries, the state of the tamper-evidence chain, and the
 * export an auditor asks for.
 *
 * <p>Nothing here decides anything: every block is a service call that authorizes itself, and a
 * refusal is shown rather than swallowed. The trail is paged in the database, so the tab shows one
 * bounded page and says so - the export is what contains everything.
 */
final class TenantAuditPanel {

	/** The export formats the audit module writes. Kept as names so the console needs no audit types. */
	private static final List<String> FORMATS = List.of("JSONL", "CSV");

	private TenantAuditPanel() {
	}

	static Component of(TenantConsoleService service, TenantDetails tenant, int pageSize) {
		String tenantId = tenant.getTenantId();
		long total = service.auditEntryCount(tenantId);

		KeyValueList chain = Components.keyValueList().asFields();
		chain.addItem("Chain", "Not verified yet");

		Button verify = new Button("Verify chain", event -> verify(service, tenantId, chain));
		Button export = new Button("Export…", event -> export(service, tenantId));
		export.addThemeVariants(ButtonVariant.PRIMARY);
		// The actions fill their grid cell: a phone gets two full-height touch targets rather than
		// two buttons sized to their labels.
		verify.setWidthFull();
		export.setWidthFull();

		Paragraph note = new Paragraph(total > pageSize
				? "Showing the newest " + pageSize + " of " + total + " entries. The export contains all of them."
				: total + (total == 1 ? " entry." : " entries."));

		// The type witness matters: without it the row loader's parameter is inferred as Object.
		DetailList<TenantDetails, AuditEntrySummary> entries = Components
				.<TenantDetails, AuditEntrySummary>detailList("Audit trail", AuditEntrySummary.class,
						item -> service.auditEntries(item.getTenantId(), 0, pageSize))
				.column(AuditEntrySummary::createdAt, "When")
				.column(AuditEntrySummary::action, "Action")
				.column(AuditEntrySummary::actor, "Actor")
				.column(AuditEntrySummary::severity, "Severity")
				.column(AuditEntrySummary::description, "Description")
				.emptyState("No audit entries", "Nothing was recorded for this tenant.")
				.build();
		entries.onItemSelected(tenant);

		// A row is a twelve-column grid and a bare child takes one column, which is narrower than a
		// label: each action therefore declares its own span - half the width below the desktop
		// breakpoint, a quarter of it above.
		Div actions = Components.row()
				.add(Components.column().span(6).at(ViewMode.DESKTOP, 4).add(verify).build(),
						Components.column().span(6).at(ViewMode.DESKTOP, 4).add(export).build())
				.build();

		return Components.column().add(actions, note, chain, entries).build();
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

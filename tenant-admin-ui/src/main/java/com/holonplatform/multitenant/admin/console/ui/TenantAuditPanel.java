package com.holonplatform.multitenant.admin.console.ui;

import java.util.List;
import java.util.Optional;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.admin.console.AuditEntrySummary;
import com.holonplatform.multitenant.admin.console.AuditVerificationSummary;
import com.holonplatform.multitenant.admin.console.TenantConsoleService;
import com.holonplatform.vaadin.flow.components.CssClasses;
import com.holonplatform.vaadin.flow.components.SingleSelect;
import com.holonplatform.vaadin.flow.components.support.ColSpan;
import com.holonplatform.vaadin.flow.components.support.ViewMode;
import com.holonplatform.vaadin.flow.util.LucideIcon;
import com.iyensoft.vaadin.flow.components.Alert;
import com.iyensoft.vaadin.flow.components.Chip;
import com.iyensoft.vaadin.flow.components.ChipGroup;
import com.iyensoft.vaadin.flow.components.Components;
import com.iyensoft.vaadin.flow.components.DetailList;
import com.iyensoft.vaadin.flow.components.Panel;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.html.Anchor;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.data.provider.ListDataProvider;
import com.vaadin.flow.server.streams.DownloadHandler;

/**
 * The tenant's audit trail: whether it can still be trusted, the newest entries narrowed by the one
 * filter the audit module can answer, and the export an auditor asks for.
 *
 * <p>Every block is a framework component and nothing here decides anything: each read and write is
 * a service call that authorizes itself, and a refusal is shown rather than swallowed. The trail is
 * paged in the database, so the panel shows one bounded page and says in its header how many there
 * are - the export is what contains everything.
 *
 * <h2>Why one filter at a time</h2>
 * <p>The audit module narrows a trail by action or by severity, and counts a severity but not an
 * action. Offering both at once would show a page whose size nobody knows, so choosing one puts the
 * other control back to "all" and the service refuses the combination as well.
 */
final class TenantAuditPanel {

	/** The export formats the audit module writes. Kept as names so the console needs no audit types. */
	private static final List<String> FORMATS = List.of("JSONL", "CSV");

	/** The chip that means "every severity". */
	private static final String ALL_SEVERITIES = "All severities";

	private TenantAuditPanel() {
	}

	static Component of(TenantConsoleService service, TenantDetails tenant, int pageSize) {
		String tenantId = tenant.getTenantId();
		TrailFilter filter = new TrailFilter();

		// The chain is a state an operator reads, not a table: one alert, replaced in place when the
		// chain is verified, with the action that verifies it in the panel header.
		Alert chain = Components.alert(Alert.Variant.INFO)
				.icon(LucideIcon.SHIELD.create())
				.title("Not verified yet")
				.description("Verify the chain to confirm that no entry of this trail was altered.")
				.build();
		Panel chainPanel = Components.detailPanel("Tamper-evidence chain")
				.actions(Components.button().text("Verify chain").icon(LucideIcon.CHECK_CIRCLE)
						.withClickListener(event -> verify(service, tenantId, chain)).build())
				.content(chain)
				.build();

		// Severity is a short closed set, so it is a chip row; an action is one of thirty-two, so it
		// stays a select.
		ChipGroup severities = ChipGroup.create().wrap();
		severities.addChip(Chip.of(ALL_SEVERITIES), true);
		service.auditSeverities().forEach(name -> severities.addChip(Chip.of(name)));

		SingleSelect<String> actions = Components.input.singleSimpleSelect(String.class)
				.label("Action")
				.dataSource(new ListDataProvider<>(service.auditActions()))
				.emptySelectionAllowed(true)
				.emptySelectionCaption("All actions")
				.fullWidth()
				.build();

		// The count belongs beside the list it counts, so it sits in the panel header.
		Span note = Components.span().build();

		// The type witness matters: without it the row loader's parameter is inferred as Object.
		DetailList<TenantDetails, AuditEntrySummary> entries = Components
				.<TenantDetails, AuditEntrySummary>detailList("Audit trail", AuditEntrySummary.class,
						item -> load(service, item.getTenantId(), filter, pageSize))
				.details(note)
				.actions(Components.button().text("Export…").icon(LucideIcon.DOWNLOAD)
						.withClickListener(event -> export(service, tenantId)).build())
				.column(AuditEntrySummary::createdAt, "When")
				.column(AuditEntrySummary::action, "Action")
				.column(AuditEntrySummary::actor, "Actor")
				.column(AuditEntrySummary::severity, "Severity")
				.column(AuditEntrySummary::description, "Description")
				.emptyState("No audit entries", "Nothing was recorded for this tenant.")
				.build();

		Runnable reload = () -> {
			note.setText(note(service, tenantId, filter, pageSize));
			entries.onItemSelected(tenant);
		};

		severities.onSelect(event -> {
			if (filter.resetting) {
				return;
			}
			filter.resetting = true;
			try {
				filter.severity = ALL_SEVERITIES.equals(event.getLabel()) ? null : event.getLabel();
				if (filter.severity != null) {
					// One filter at a time: the other control goes back to "all" rather than combining.
					actions.clear();
					filter.action = null;
				}
			} finally {
				filter.resetting = false;
			}
			reload.run();
		});

		actions.addValueChangeListener(event -> {
			if (filter.resetting) {
				return;
			}
			filter.resetting = true;
			try {
				filter.action = blankToNull(event.getValue());
				if (filter.action != null) {
					severities.select(0);
					filter.severity = null;
				}
			} finally {
				filter.resetting = false;
			}
			reload.run();
		});

		reload.run();

		return Components.layout(chainPanel, filters(severities, actions), entries)
				.vertical().spacing().fullWidth().build();
	}

	/** The two controls side by side on a desktop and stacked on a phone. */
	private static Component filters(ChipGroup severities, SingleSelect<String> actions) {
		return Components.row().styleName(CssClasses.CLASS_ITEMS_END)
				.add(Components.column().span(ColSpan.COL_12).at(ViewMode.DESKTOP, ColSpan.COL_8)
								.add(severities),
						Components.column().span(ColSpan.COL_12).at(ViewMode.DESKTOP, ColSpan.COL_4)
								.add(actions.getComponent()))
				.build();
	}

	private static String blankToNull(String value) {
		return value == null || value.isBlank() ? null : value;
	}

	/** One page of the filtered trail; a refusal is shown and the list is left empty. */
	private static List<AuditEntrySummary> load(TenantConsoleService service, String tenantId, TrailFilter filter,
			int pageSize) {
		try {
			return service.auditEntries(tenantId, filter.severity, filter.action, 0, pageSize);
		} catch (RuntimeException e) {
			TenantsListView.problem(TenantsListView.message(e));
			return List.of();
		}
	}

	/**
	 * What the panel shows, stated honestly and shortly: a count when the audit module can count the
	 * filter, and "cannot be counted" when it cannot - the export dialog says where the whole trail
	 * is. The filter itself is visible in the controls right above, so only its name is repeated.
	 */
	private static String note(TenantConsoleService service, String tenantId, TrailFilter filter, int pageSize) {
		Optional<Long> total;
		try {
			total = service.auditEntryCount(tenantId, filter.severity, filter.action);
		} catch (RuntimeException e) {
			return TenantsListView.message(e);
		}
		String scope = filter.action != null ? filter.action : filter.severity;
		String suffix = scope == null ? "" : " · " + scope;
		if (total.isEmpty()) {
			return "Newest " + pageSize + " entries" + suffix + " · cannot be counted";
		}
		long count = total.get();
		if (count > pageSize) {
			return "Newest " + pageSize + " of " + count + " entries" + suffix;
		}
		return count + (count == 1 ? " entry" : " entries") + suffix;
	}

	private static void verify(TenantConsoleService service, String tenantId, Alert chain) {
		AuditVerificationSummary result;
		try {
			result = service.verifyAuditChain(tenantId);
		} catch (RuntimeException e) {
			TenantsListView.problem(TenantsListView.message(e));
			return;
		}
		chain.setVariant(result.valid() ? Alert.Variant.SUCCESS : Alert.Variant.DESTRUCTIVE);
		chain.setIcon((result.valid() ? LucideIcon.CHECK_CIRCLE : LucideIcon.TRIANGLE_ALERT).create());
		chain.setTitle(result.valid() ? "The chain is valid" : "The chain is not valid");
		chain.setDescription(result.valid()
				? scanned(result) + " The chain starts at " + TenantsListView.text(result.chainStartPreviousHash()) + "."
				: "The first broken entry is " + TenantsListView.text(result.firstInvalidEntryId()) + ": "
						+ TenantsListView.text(result.reason()) + " " + scanned(result));
	}

	private static String scanned(AuditVerificationSummary result) {
		return result.entriesScanned() + " entries scanned, " + result.hashedEntries() + " hashed, "
				+ result.unhashedEntries() + " unhashed.";
	}

	private static void export(TenantConsoleService service, String tenantId) {
		SingleSelect<String> format = Components.input.singleSimpleSelect(String.class)
				.label("Format")
				.dataSource(new ListDataProvider<>(FORMATS))
				.fullWidth()
				.build();
		format.setValue(FORMATS.get(0));

		Components.alertDialog()
				.title("Export the audit trail")
				.description("Every entry of the tenant is written, oldest first, with the hashes that let the "
						+ "archive be verified later.")
				.bodyContent(format.getComponent())
				.cancelText("Cancel")
				.confirmText("Export")
				.alertRole(false)
				.onConfirm(() -> download(service, tenantId, format.getValue()))
				.open();
	}

	private static void download(TenantConsoleService service, String tenantId, String format) {
		Optional<DownloadHandler> resource;
		try {
			resource = service.auditExport(tenantId, format);
		} catch (RuntimeException e) {
			TenantsListView.problem(TenantsListView.message(e));
			return;
		}
		if (resource.isEmpty()) {
			TenantsListView.problem("The audit trail of this tenant cannot be exported");
			return;
		}
		// A download handler serves the file as an attachment, so no download attribute is needed.
		Components.alertDialog()
				.title("Audit trail of " + tenantId)
				.description("The file holds every entry, not only the page on screen.")
				.bodyContent(new Anchor(resource.get(), "Download the export"))
				.withCancelButton(false)
				.confirmText("Done")
				.alertRole(false)
				.open();
	}

	/**
	 * The one filter that is active. The audit module answers severity or action, never both; the
	 * flag keeps the two controls from clearing each other while one of them is reset in code.
	 */
	private static final class TrailFilter {

		private String severity;
		private String action;
		private boolean resetting;
	}
}

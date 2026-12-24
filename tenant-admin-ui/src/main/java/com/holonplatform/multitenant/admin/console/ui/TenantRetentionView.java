package com.holonplatform.multitenant.admin.console.ui;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.holonplatform.multitenant.admin.console.TenantConsoleProperties;
import com.holonplatform.multitenant.admin.console.TenantConsoleService;
import com.holonplatform.multitenant.admin.console.TenantRetention;
import com.holonplatform.vaadin.flow.util.LucideIcon;
import com.iyensoft.vaadin.flow.components.AccessPolicy;
import com.iyensoft.vaadin.flow.components.Alert;
import com.iyensoft.vaadin.flow.components.Components;
import com.iyensoft.vaadin.flow.components.Highlight.AccentColor;
import com.iyensoft.vaadin.flow.components.KeyValueList;
import com.iyensoft.vaadin.flow.components.StatusBadge;
import com.iyensoft.vaadin.flow.components.builders.DesktopListPresentation;
import com.iyensoft.vaadin.flow.components.builders.EntityListBuilder;
import com.iyensoft.vaadin.flow.components.builders.EntityListBuilder.PhoneRow;
import com.iyensoft.vaadin.flow.components.builders.PhoneListPresentation;
import com.iyensoft.vaadin.flow.components.utils.UIUtils;
import com.iyensoft.vaadin.flow.internal.components.entity.EntityListView;
import com.vaadin.flow.component.breadcrumbs.BreadcrumbsItem;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.data.renderer.ComponentRenderer;
import com.vaadin.flow.router.PageTitle;

/**
 * The retention screen: every tombstoned tenant, with what its record says about the data it left
 * behind.
 *
 * <p>The rows are a projection of the registry row ({@link TenantRetention}), so the screen knows
 * nothing about how lifecycle state is stored, and the console service reads the registry in the
 * same declared order as the tenant list and refuses a sort it cannot translate.
 *
 * <p>Nothing here is an action: the disposition of a tenant's data is applied by the offboarding
 * reaper, and a console that could run it from a row would make an irreversible step a click. What
 * an operator can do is read the record, including the evidence the purge wrote.
 */
@PageTitle("Retention — Tenant console")
public final class TenantRetentionView extends EntityListView<TenantRetention> {

	/** One state-to-colour declaration for this screen; an unknown state stays neutral. */
	private static final Map<String, AccentColor> STATE_TONES = Map.of(
			TenantRetention.State.RETENTION_RUNNING.name(), AccentColor.INFO,
			TenantRetention.State.RETENTION_ELAPSED.name(), AccentColor.WARNING,
			TenantRetention.State.DISPOSITION_APPLIED.name(), AccentColor.INFO,
			TenantRetention.State.COMPLETED.name(), AccentColor.SUCCESS,
			TenantRetention.State.FAILED.name(), AccentColor.ERROR);

	private final TenantConsoleService service;
	private final TenantConsoleProperties properties;

	public TenantRetentionView(TenantConsoleService service, TenantConsoleProperties properties) {
		this.service = service;
		this.properties = properties;
	}

	@Override
	protected EntityListBuilder<TenantRetention> define() {
		return Components.entityList(TenantRetention.class)
				.rows(service::retention)
				.count(service::retentionCount)
				.positionOf(service::retentionPositionOf)
				.route(TenantRetentionView.class)
				.detail(TenantDetailView.class)
				.title("Retention")
				.accessRequires(AccessPolicy.key(TenantConsoleService.RESOURCE, AccessPolicy.READ),
						"The tenant console needs the tenants:READ permission.")
				// The service answers the closed filter set and nothing else.
				.advancedFilters(false)
				.banner(() -> Components.alert(Alert.Variant.INFO)
						.icon(LucideIcon.INFO.create())
						.title("What this screen shows")
						.description("Every tombstoned tenant, with when it was terminated, how long its data is "
								+ "kept, and how far the disposition got. It cannot show when the reaper will next "
								+ "run, whether the export file written at termination still exists, or data the "
								+ "platform never recorded.")
						.build())
				.header(total -> Components.materialHeader()
						.breadcrumb(new BreadcrumbsItem("Retention"))
						.headline("Retention", Components.span().text(total + " tombstoned").build())
						.subtitle(Components.span().text("What happens to the data of a terminated tenant").build())
						.build())
				.statusTones(row -> row.state().name(), STATE_TONES)
				.on(DesktopListPresentation.<TenantRetention>builder()
						.pageSize(properties.getPageSize())
						// The disposition is not a column of its own: it is named in the sentence, which
						// is where an operator reads what happens to the data.
						.columns("tenant", "tenantId", "terminatedAt", "purgeAfter", "state", "summary")
						.columnHeader("tenant", "Tenant")
						.columnHeader("tenantId", "Tenant ID")
						.columnHeader("terminatedAt", "Terminated")
						.columnHeader("purgeAfter", "Purge after")
						.columnHeader("state", "State")
						.columnHeader("summary", "What the record says")
						.columnStyler(TenantRetentionView::styleColumns)
						.build())
				.searchPrompt("Search by tenant name or ID…")
				.on(PhoneListPresentation.<TenantRetention>builder()
						// The deadline is the date alone: a full timestamp would take the room the tenant's
						// name and the sentence need.
						.row(row -> new PhoneRow(UIUtils.initials(row.getTenant()), row.getTenant(), row.getSummary(),
								deadline(row.getPurgeAfter()), tone(row), stateLabel(row.state()), tone(row)))
						.build())
				.idOf(TenantRetention::getTenantId)
				.rowAction(LucideIcon.SCROLL_TEXT, "Evidence…", this::evidence);
	}

	private static AccentColor tone(TenantRetention row) {
		return STATE_TONES.get(row.state().name());
	}

	/** The retention deadline as a phone row value: the date, or an em dash when none is recorded. */
	private static String deadline(String purgeAfter) {
		return purgeAfter.length() >= 10 ? purgeAfter.substring(0, 10) : purgeAfter;
	}

	/** The state as an operator reads it; an enum name would show its underscores. */
	private static String stateLabel(TenantRetention.State state) {
		return switch (state) {
			case RETENTION_RUNNING -> "Retention running";
			case RETENTION_ELAPSED -> "Retention elapsed";
			case DISPOSITION_APPLIED -> "Disposition applied";
			case COMPLETED -> "Completed";
			case FAILED -> "Failed";
			case UNKNOWN -> "Unknown";
		};
	}

	private static void styleColumns(List<? extends Grid.Column<TenantRetention>> columns) {
		// No column is sortable: the registry is read in display-name order and a sort is refused,
		// so a sortable header would offer an ordering that silently does not happen.
		columns.forEach(column -> column.setWidth("140px").setFlexGrow(1).setSortable(false));
		column(columns, "tenant").ifPresent(column -> column.setWidth("160px").setFlexGrow(0));
		column(columns, "tenantId").ifPresent(column -> column.setWidth("115px").setFlexGrow(0));
		column(columns, "terminatedAt").ifPresent(column -> column.setWidth("170px").setFlexGrow(0));
		column(columns, "purgeAfter").ifPresent(column -> column.setWidth("170px").setFlexGrow(0));
		column(columns, "state").ifPresent(column -> column.setWidth("165px").setFlexGrow(0)
				.setRenderer(new ComponentRenderer<StatusBadge, TenantRetention>(
						row -> Components.statusBadge(stateLabel(row.state()), tone(row)))));
		// The sentence is what this screen is for, so it gets the room the other columns do not
		// need; a cell that still does not fit says so in its tooltip.
		column(columns, "summary").ifPresent(column -> column.setWidth("360px").setFlexGrow(1)
				.setTooltipGenerator(TenantRetention::getSummary));
	}

	private static Optional<? extends Grid.Column<TenantRetention>> column(
			List<? extends Grid.Column<TenantRetention>> columns, String key) {
		return columns.stream().filter(column -> key.equals(column.getKey())).findFirst();
	}

	// ── this screen's own handler ───────────────────────────────────────────────────────

	/**
	 * What offboarding recorded, oldest first. Each entry is {@code PHASE|timestamp|details},
	 * written so it survives the tenant's own data; the purge entry names the participants and the
	 * tables they could not cover.
	 */
	private void evidence(TenantRetention row) {
		KeyValueList list = Components.keyValueList();
		try {
			List<String> entries = service.evidence(row.getTenantId());
			if (entries.isEmpty()) {
				list.addItem("No evidence", "Nothing was recorded for this tenant.");
			}
			for (String entry : entries) {
				String[] parts = entry.split("\\|", 3);
				list.addItem(parts[0] + " · " + (parts.length > 1 ? parts[1] : ""),
						parts.length > 2 ? parts[2] : "");
			}
		} catch (RuntimeException e) {
			TenantsListView.problem(TenantsListView.message(e));
			return;
		}
		Components.alertDialog()
				.title("Evidence of " + row.getTenant())
				.description("What offboarding recorded, oldest first. The purge entry names the participants "
						+ "that erased data and the tables they could not cover.")
				.bodyContent(list)
				.withCancelButton(false)
				.confirmText("Done")
				.alertRole(false)
				.open();
	}
}

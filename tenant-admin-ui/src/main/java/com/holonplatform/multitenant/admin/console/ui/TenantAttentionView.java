package com.holonplatform.multitenant.admin.console.ui;

import java.util.List;
import java.util.Optional;

import com.holonplatform.multitenant.admin.console.TenantAttention;
import com.holonplatform.multitenant.admin.console.TenantConsoleProperties;
import com.holonplatform.multitenant.admin.console.TenantConsoleService;
import com.holonplatform.multitenant.lifecycle.OffboardingState;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleSnapshot;
import com.holonplatform.multitenant.onboarding.TenantOnboardingResult;
import com.holonplatform.vaadin.flow.util.LucideIcon;
import com.iyensoft.vaadin.flow.components.AccessPolicy;
import com.iyensoft.vaadin.flow.components.Alert;
import com.iyensoft.vaadin.flow.components.Components;
import com.iyensoft.vaadin.flow.components.Highlight.AccentColor;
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
 * The operations screen: every tenant that is not operating normally, why it is not, and the one
 * action that applies to it.
 *
 * <p>The rows are a projection of the registry ({@link TenantAttention}), so the screen itself
 * knows nothing about how lifecycle state is stored; the console service reads the registry in the
 * same declared order as the tenant list and refuses a sort it cannot translate, so no column here
 * is sortable either.
 *
 * <p>What the screen deliberately does not show is said on the screen: it lists recorded state, not
 * the jobs that change it. No platform service records when a reaper or a reconciler last ran, so
 * an operator cannot be told here that a stuck tenant is about to be recovered.
 */
@PageTitle("Needs attention — Tenant console")
public final class TenantAttentionView extends EntityListView<TenantAttention> {

	private final TenantConsoleService service;
	private final TenantConsoleProperties properties;

	public TenantAttentionView(TenantConsoleService service, TenantConsoleProperties properties) {
		this.service = service;
		this.properties = properties;
	}

	@Override
	protected EntityListBuilder<TenantAttention> define() {
		return Components.entityList(TenantAttention.class)
				.rows(service::attention)
				.count(service::attentionCount)
				.positionOf(service::attentionPositionOf)
				.route(TenantAttentionView.class)
				.detail(TenantDetailView.class)
				.title("Needs attention")
				.accessRequires(AccessPolicy.key(TenantConsoleService.RESOURCE, AccessPolicy.READ),
						"The tenant console needs the tenants:READ permission.")
				// The service answers the closed filter set and nothing else.
				.advancedFilters(false)
				.banner(() -> Components.alert(Alert.Variant.INFO)
						.icon(LucideIcon.INFO.create())
						.title("What this screen shows")
						.description("Every tenant that is provisioning, suspended or deleted, with what its own record "
								+ "says about it. It cannot say when a stuck tenant will be recovered: the scheduled "
								+ "jobs screen shows when a job last ran, and nothing records when one runs next.")
						.build())
				.header(total -> Components.materialHeader()
						.breadcrumb(new BreadcrumbsItem("Needs attention"))
						.headline("Needs attention", Components.span().text(total + " tenants").build())
						.subtitle(Components.span().text("Not operating normally").build())
						.build())
				.statusTones(row -> row.getStatus().name(), TenantsListView.STATUS_TONES)
				.on(DesktopListPresentation.<TenantAttention>builder()
						.pageSize(properties.getPageSize())
						.columns("tenant", "tenantId", "status", "why", "since")
						.columnHeader("tenant", "Tenant")
						.columnHeader("tenantId", "Tenant ID")
						.columnHeader("status", "Status")
						.columnHeader("why", "Why")
						.columnHeader("since", "Since")
						.columnStyler(TenantAttentionView::styleColumns)
						.build())
				.searchPrompt("Search by tenant name or ID…")
				.on(PhoneListPresentation.<TenantAttention>builder()
						.row(row -> new PhoneRow(UIUtils.initials(row.getTenant()), row.getTenant(), row.getWhy(),
								TenantsListView.label(row.getStatus()), tone(row), row.getSince(), null))
						.build())
				.idOf(TenantAttention::getTenantId)
				.rowAction(LucideIcon.REFRESH_CW, "Resume provisioning",
						row -> row.next() == TenantAttention.NextStep.RESUME_PROVISIONING, this::resumeProvisioning)
				.rowAction(LucideIcon.PLAY, "Activate", row -> row.next() == TenantAttention.NextStep.ACTIVATE,
						this::activate)
				.rowAction(LucideIcon.CIRCLE_PLAY, "Resume termination",
						row -> row.next() == TenantAttention.NextStep.RESUME_TERMINATION, this::resumeTermination);
	}

	private static AccentColor tone(TenantAttention row) {
		return TenantsListView.STATUS_TONES.get(row.getStatus().name());
	}

	private static void styleColumns(List<? extends Grid.Column<TenantAttention>> columns) {
		// No column is sortable: the registry is read in display-name order and a sort is refused,
		// so a sortable header would offer an ordering that silently does not happen.
		columns.forEach(column -> column.setWidth("140px").setFlexGrow(1).setSortable(false));
		column(columns, "tenant").ifPresent(column -> column.setWidth("200px").setFlexGrow(0));
		column(columns, "tenantId").ifPresent(column -> column.setWidth("140px").setFlexGrow(0));
		column(columns, "status").ifPresent(column -> column.setWidth("150px").setFlexGrow(0)
				.setRenderer(new ComponentRenderer<StatusBadge, TenantAttention>(
						row -> Components.statusBadge(TenantsListView.label(row.getStatus()), tone(row)))));
		// The reason is what this screen is for, so it gets the room the other columns do not need.
		// A cell that still does not fit says so in its tooltip rather than hiding the rest for good.
		column(columns, "why").ifPresent(column -> column.setWidth("460px").setFlexGrow(1)
				.setTooltipGenerator(TenantAttention::getWhy));
		column(columns, "since").ifPresent(column -> column.setWidth("170px").setFlexGrow(0));
	}

	private static Optional<? extends Grid.Column<TenantAttention>> column(
			List<? extends Grid.Column<TenantAttention>> columns, String key) {
		return columns.stream().filter(column -> key.equals(column.getKey())).findFirst();
	}

	// ── this screen's own handlers ──────────────────────────────────────────────────────

	private void resumeProvisioning(TenantAttention row) {
		TenantsListView.run(row.getTenant() + " provisioned", () -> {
			TenantOnboardingResult result = service.resumeProvisioning(row.getTenantId());
			if (!result.success()) {
				throw new IllegalStateException(result.errorMessage());
			}
		});
	}

	private void activate(TenantAttention row) {
		TenantsListView.run(row.getTenant() + " activated", () -> service.activate(row.getTenantId()));
	}

	private void resumeTermination(TenantAttention row) {
		TenantsListView.run("Termination of " + row.getTenant() + " resumed", () -> {
			TenantLifecycleSnapshot snapshot = service.resumeTermination(row.getTenantId());
			if (snapshot.state() == OffboardingState.TERMINATING) {
				throw new IllegalStateException("Still waiting: " + TenantsListView.text(snapshot.failure()));
			}
		});
	}
}

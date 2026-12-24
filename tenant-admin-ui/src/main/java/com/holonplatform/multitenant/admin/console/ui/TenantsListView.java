package com.holonplatform.multitenant.admin.console.ui;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.admin.console.TenantConsoleFilter;
import com.holonplatform.multitenant.admin.console.TenantConsoleProperties;
import com.holonplatform.multitenant.admin.console.TenantConsoleService;
import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingRequest;
import com.holonplatform.multitenant.lifecycle.OffboardingState;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleSnapshot;
import com.holonplatform.vaadin.flow.util.LucideIcon;
import com.iyensoft.vaadin.flow.components.AccessPolicy;
import com.iyensoft.vaadin.flow.components.Components;
import com.iyensoft.vaadin.flow.components.Highlight.AccentColor;
import com.iyensoft.vaadin.flow.components.Responsive;
import com.iyensoft.vaadin.flow.components.StatusBadge;
import com.iyensoft.vaadin.flow.components.builders.DesktopListPresentation;
import com.iyensoft.vaadin.flow.components.builders.EntityListBuilder;
import com.iyensoft.vaadin.flow.components.builders.EntityListBuilder.PhoneRow;
import com.iyensoft.vaadin.flow.components.builders.PhoneListPresentation;
import com.iyensoft.vaadin.flow.components.utils.UIUtils;
import com.iyensoft.vaadin.flow.internal.components.entity.EntityListView;
import com.vaadin.flow.component.AttachEvent;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.breadcrumbs.BreadcrumbsItem;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.data.renderer.ComponentRenderer;
import com.vaadin.flow.router.PageTitle;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The operator's entry point: every tenant, with the actions that apply to the row.
 *
 * <p>Only what is specific to tenants is declared here - the table, the phone feed, the split and
 * the empty states are the framework's. Two declarations are deliberate rather than inherited:
 * the advanced filter panel is off, because the console translates a closed set of filters (the
 * status and plan chips) and refuses anything else; and no column is sortable, because the
 * console reads the registry in one declared order and refuses a sort it cannot translate.
 */
@PageTitle("Tenants — Tenant console")
public final class TenantsListView extends EntityListView<TenantDetails> {

	private static final Logger log = LoggerFactory.getLogger(TenantsListView.class);

	/** One status-to-colour declaration, used by the grid badge, the phone row, the detail and the form. */
	static final Map<String, AccentColor> STATUS_TONES = Map.of(TenantStatus.ACTIVE.name(), AccentColor.SUCCESS,
			TenantStatus.PROVISIONING.name(), AccentColor.INFO, TenantStatus.SUSPENDED.name(), AccentColor.WARNING,
			TenantStatus.DELETED.name(), AccentColor.ERROR);

	/**
	 * The confirmation an action left behind, kept in the session across the reload that replaces the
	 * screen: a notification belongs to the page it was opened on, and the reload would destroy it
	 * before an operator could read it.
	 */
	private static final String PENDING_NOTICE = TenantsListView.class.getName() + ".pendingNotice";

	private final TenantConsoleService service;
	private final TenantConsoleProperties properties;

	public TenantsListView(TenantConsoleService service, TenantConsoleProperties properties) {
		this.service = service;
		this.properties = properties;
	}

	@Override
	protected EntityListBuilder<TenantDetails> define() {
		return Components.entityList(TenantDetails.class)
				.rows(service::fetch)
				.count(service::count)
				.positionOf(service::positionOf)
				.route(TenantsListView.class)
				.detail(TenantDetailView.class)
				.title("Tenants")
				.accessRequires(AccessPolicy.key(TenantConsoleService.RESOURCE, AccessPolicy.READ),
						"The tenant console needs the tenants:READ permission.")
				// The console accepts the chips below and nothing else: a filter panel would offer
				// filters the service refuses.
				.advancedFilters(false)
				.header(total -> Components.materialHeader()
						.breadcrumb(new BreadcrumbsItem("Tenants"))
						.headline("Tenants", Components.span().text(total + " total").build())
						.subtitle(Components.span().text(summary(service)).build())
						.build())
				.chips("All", null)
				.chips("Active", TenantConsoleFilter.status(TenantStatus.ACTIVE))
				.chips("Provisioning", TenantConsoleFilter.status(TenantStatus.PROVISIONING))
				.chips("Suspended", TenantConsoleFilter.status(TenantStatus.SUSPENDED))
				.chips("Deleted", TenantConsoleFilter.status(TenantStatus.DELETED))
				.chips("Free", TenantConsoleFilter.plan(TenantPlan.FREE))
				.chips("Starter", TenantConsoleFilter.plan(TenantPlan.STARTER))
				.chips("Professional", TenantConsoleFilter.plan(TenantPlan.PROFESSIONAL))
				.chips("Enterprise", TenantConsoleFilter.plan(TenantPlan.ENTERPRISE))
				.statusTones(tenant -> tenant.getStatus().name(), STATUS_TONES)
				.on(DesktopListPresentation.<TenantDetails>builder()
						.pageSize(properties.getPageSize())
						.stats(() -> stats(service))
						.columns("name", "tenantId", "plan", "status", "locale", "timezone")
						.columnHeader("name", "Tenant")
						.columnHeader("tenantId", "Tenant ID")
						.columnHeader("plan", "Plan")
						.columnHeader("status", "Status")
						.columnHeader("locale", "Locale")
						.columnHeader("timezone", "Time zone")
						.columnStyler(TenantsListView::styleColumns)
						.build())
				.searchPrompt("Search by tenant name or ID…")
				.on(PhoneListPresentation.<TenantDetails>builder()
						.row(tenant -> new PhoneRow(UIUtils.initials(display(tenant)), display(tenant),
								tenant.getTenantId() + " · " + text(tenant.getLocale()), label(tenant.getPlan()), null,
								label(tenant.getStatus()), tone(tenant)))
						.build())
				.idOf(TenantDetails::getTenantId)
				.rowAction(LucideIcon.PAUSE, "Suspend", tenant -> tenant.getStatus() == TenantStatus.ACTIVE,
						this::suspend)
				.rowAction(LucideIcon.PLAY, "Activate", tenant -> tenant.getStatus() == TenantStatus.SUSPENDED,
						this::activate)
				.destructiveRowAction(LucideIcon.TRASH, "Terminate…",
						tenant -> tenant.getStatus() != TenantStatus.DELETED, this::terminate)
				.create("New tenant", TenantProvisioningView.class);
	}

	@Override
	protected void onAttach(AttachEvent event) {
		super.onAttach(event);
		pendingNotice(event);
	}

	// ── shared with the detail and the forms ─────────────────────────────────────────────

	/** The name an operator reads: the display name, falling back to the id. */
	static String display(TenantDetails tenant) {
		return tenant.getName() != null && !tenant.getName().isBlank() ? tenant.getName() : tenant.getTenantId();
	}

	/** An enum constant as a label: {@code PROVISIONING} reads "Provisioning". */
	static String label(Enum<?> value) {
		if (value == null) {
			return "—";
		}
		String lower = value.name().toLowerCase(Locale.ROOT);
		return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
	}

	/** Any value as text, with an em dash for what is not set. */
	static String text(Object value) {
		return value == null || String.valueOf(value).isBlank() ? "—" : String.valueOf(value);
	}

	static AccentColor tone(TenantDetails tenant) {
		return STATUS_TONES.get(tenant.getStatus().name());
	}

	/** The features the tenant can actually use: its plan's plus the ones granted to it. */
	static List<String> effectiveFeatures(TenantDetails tenant) {
		TreeSet<String> features = new TreeSet<>(tenant.getPlan().defaultFeatures());
		features.addAll(tenant.getFeatures());
		return List.copyOf(features);
	}

	/** The admin email onboarding recorded on the tenant, if any. */
	static String adminEmail(TenantDetails tenant) {
		return tenant.getAttributes().get("adminEmail");
	}

	/** The message to show an operator: the exception's own words, which are written for them. */
	static String message(Throwable error) {
		String message = error.getMessage();
		return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
	}

	/**
	 * Runs an operator action and reloads the screen it was started from, so the row shows the
	 * new state. A refusal is shown, never swallowed: the services decide, the screen reports.
	 */
	static void run(String success, Runnable action) {
		try {
			action.run();
			confirm(success);
		} catch (RuntimeException e) {
			// Shown and logged: the message is written for the operator, the stack trace is what the
			// server needs to explain a refusal that only the operator would otherwise see.
			log.warn("The operator action reported as '{}' failed", success, e);
			problem(message(e));
		}
	}

	/**
	 * Confirms an action and reloads the screen it was started from. The confirmation is not opened
	 * here: a notification belongs to the page it was opened on, and the reload that follows would
	 * destroy it before an operator could read it. It waits in the session instead, and
	 * {@link #pendingNotice(AttachEvent)} opens it on the screen the reload builds.
	 */
	static void confirm(String text) {
		UI.getCurrent().getSession().setAttribute(PENDING_NOTICE, text);
		UI.getCurrent().getPage().reload();
	}

	/**
	 * Opens the confirmation an earlier action left behind, once: the session holds it only until the
	 * reloaded screen is attached, so a later reload shows nothing.
	 */
	static void pendingNotice(AttachEvent event) {
		Object pending = event.getUI().getSession().getAttribute(PENDING_NOTICE);
		if (pending instanceof String text) {
			event.getUI().getSession().setAttribute(PENDING_NOTICE, null);
			notice(text);
		}
	}

	/** A confirmation, in the framework's own notification. */
	static void notice(String text) {
		Components.notification().text(text).success().duration(5000).bottomEnd().build().open();
	}

	/** A refusal or a failure: shown in the middle of the screen until it is dismissed. */
	static void problem(String text) {
		Components.notification().text(text).error().duration(8000).middle().closeButton(true).build().open();
	}

	/** Whether an operator has written nothing yet. */
	static boolean blank(String value) {
		return value == null || value.isBlank();
	}

	// ── this screen's own handlers ──────────────────────────────────────────────────────

	private void suspend(TenantDetails tenant) {
		SuspendTenantDialog.open(tenant, reason -> run(display(tenant) + " suspended",
				() -> service.suspend(tenant.getTenantId(), reason)));
	}

	private void activate(TenantDetails tenant) {
		run(display(tenant) + " activated", () -> service.activate(tenant.getTenantId()));
	}

	private void terminate(TenantDetails tenant) {
		TerminateTenantDialog.open(tenant, service, request -> show(terminate(service, request)));
	}

	/** Carries out a termination and turns its outcome into the sentence an operator reads. */
	static TenantLifecycleResult terminate(TenantConsoleService service, TenantOffboardingRequest request) {
		try {
			TenantLifecycleSnapshot snapshot = service.terminate(request);
			if (snapshot.state() == OffboardingState.TERMINATING) {
				return new TenantLifecycleResult(snapshot, "Termination of " + request.tenantId()
						+ " is waiting: " + text(snapshot.failure()) + " It can be resumed from the tenant.");
			}
			return new TenantLifecycleResult(snapshot, request.tenantId() + " terminated. The export is at "
					+ text(snapshot.exportPath()));
		} catch (RuntimeException e) {
			return new TenantLifecycleResult(null, message(e));
		}
	}

	/** What a termination produced, and what to tell the operator about it. */
	record TenantLifecycleResult(TenantLifecycleSnapshot snapshot, String message) {
	}

	/**
	 * A termination that produced no snapshot is a refusal: nothing was written, so it is shown where
	 * the operator is and the screen is left alone. Anything else is an outcome to read, and is
	 * confirmed on the screen the reload builds.
	 */
	static void show(TenantLifecycleResult result) {
		if (result.snapshot() == null) {
			problem(result.message());
		} else {
			confirm(result.message());
		}
	}

	private static String summary(TenantConsoleService service) {
		return service.countByStatus(TenantStatus.ACTIVE) + " active · "
				+ service.countByStatus(TenantStatus.PROVISIONING) + " provisioning · "
				+ service.countByStatus(TenantStatus.SUSPENDED) + " suspended · "
				+ service.countByStatus(TenantStatus.DELETED) + " deleted";
	}

	private static Component stats(TenantConsoleService service) {
		return Responsive.statRow(
				tile("Active", service.countByStatus(TenantStatus.ACTIVE), "may access the UI", AccentColor.SUCCESS),
				tile("Provisioning", service.countByStatus(TenantStatus.PROVISIONING), "schema being created",
						AccentColor.INFO),
				tile("Suspended", service.countByStatus(TenantStatus.SUSPENDED), "access blocked, data kept",
						AccentColor.WARNING),
				tile("Deleted", service.countByStatus(TenantStatus.DELETED), "purged after retention",
						AccentColor.ERROR))
				.build();
	}

	private static Component tile(String label, long value, String detail, AccentColor accent) {
		return Components.highlight(label, String.valueOf(value))
				.details(Components.span().text(detail).build()).accentColor(accent).build();
	}

	private static void styleColumns(List<? extends Grid.Column<TenantDetails>> columns) {
		// No column is sortable: the console reads the registry in display-name order and refuses
		// a sort, so a sortable header would offer an ordering that silently does not happen.
		columns.forEach(column -> column.setWidth("140px").setFlexGrow(1).setSortable(false));
		column(columns, "name").ifPresent(column -> column.setWidth("260px").setFlexGrow(2));
		column(columns, "tenantId").ifPresent(column -> column.setWidth("140px").setFlexGrow(0));
		column(columns, "plan").ifPresent(column -> column.setWidth("140px").setFlexGrow(0));
		column(columns, "status").ifPresent(column -> column.setWidth("150px").setFlexGrow(0)
				.setRenderer(new ComponentRenderer<StatusBadge, TenantDetails>(
						tenant -> Components.statusBadge(label(tenant.getStatus()), tone(tenant)))));
		column(columns, "locale").ifPresent(column -> column.setWidth("100px").setFlexGrow(0));
		column(columns, "timezone").ifPresent(column -> column.setWidth("180px").setFlexGrow(0));
	}

	private static Optional<? extends Grid.Column<TenantDetails>> column(List<? extends Grid.Column<TenantDetails>> columns,
			String key) {
		return columns.stream().filter(column -> key.equals(column.getKey())).findFirst();
	}
}

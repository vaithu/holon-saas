package com.holonplatform.multitenant.admin.console.ui;

import static com.holonplatform.multitenant.admin.console.ui.TenantsListView.adminEmail;
import static com.holonplatform.multitenant.admin.console.ui.TenantsListView.display;
import static com.holonplatform.multitenant.admin.console.ui.TenantsListView.effectiveFeatures;
import static com.holonplatform.multitenant.admin.console.ui.TenantsListView.label;
import static com.holonplatform.multitenant.admin.console.ui.TenantsListView.notice;
import static com.holonplatform.multitenant.admin.console.ui.TenantsListView.problem;
import static com.holonplatform.multitenant.admin.console.ui.TenantsListView.run;
import static com.holonplatform.multitenant.admin.console.ui.TenantsListView.text;
import static com.holonplatform.multitenant.admin.console.ui.TenantsListView.tone;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.admin.console.InvoiceSummary;
import com.holonplatform.multitenant.admin.console.QuotaSummary;
import com.holonplatform.multitenant.admin.console.SubscriptionSummary;
import com.holonplatform.multitenant.admin.console.TenantConsoleFilter;
import com.holonplatform.multitenant.admin.console.TenantConsoleProperties;
import com.holonplatform.multitenant.admin.console.TenantConsoleService;
import com.holonplatform.multitenant.admin.console.TenantSuspensionAttributes;
import com.holonplatform.multitenant.lifecycle.OffboardingState;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleSnapshot;
import com.holonplatform.multitenant.onboarding.ProvisioningHistoryEntry;
import com.holonplatform.multitenant.onboarding.TenantOnboardingResult;
import com.holonplatform.vaadin.flow.util.LucideIcon;
import com.iyensoft.vaadin.flow.components.AccessPolicy;
import com.iyensoft.vaadin.flow.components.Alert;
import com.iyensoft.vaadin.flow.components.Components;
import com.iyensoft.vaadin.flow.components.DetailList;
import com.iyensoft.vaadin.flow.components.EntityFormMode;
import com.iyensoft.vaadin.flow.components.HeroStrip;
import com.iyensoft.vaadin.flow.components.Highlight.AccentColor;
import com.iyensoft.vaadin.flow.components.KeyValueList;
import com.iyensoft.vaadin.flow.components.Panel;
import com.iyensoft.vaadin.flow.components.builders.DesktopDetailPresentation;
import com.iyensoft.vaadin.flow.components.builders.EntityDetailBuilder;
import com.iyensoft.vaadin.flow.components.builders.EntityDetailBuilder.MasterRow;
import com.iyensoft.vaadin.flow.components.builders.EntityDetailConfigurator.ActionType;
import com.iyensoft.vaadin.flow.components.builders.PhoneDetailPresentation;
import com.iyensoft.vaadin.flow.internal.components.entity.EntityDetailView;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.breadcrumbs.BreadcrumbsItem;
import com.vaadin.flow.component.html.Anchor;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.server.streams.DownloadHandler;

/**
 * One tenant: who it is, what it subscribes to, what happened to it, and what an operator may do
 * next.
 *
 * <p>The tabs follow the lifecycle rather than the schema: provisioning says how the tenant got
 * here and can be resumed, offboarding says where a termination stands and what it did, and the
 * subscription says what the tenant pays for. Every action on the screen is a service call that
 * authorizes itself, so the screen only decides what to offer.
 */
@PageTitle("Tenant — Tenant console")
public final class TenantDetailView extends EntityDetailView<TenantDetails> {

	private final TenantConsoleService service;
	private final TenantConsoleProperties properties;

	/** One state-to-colour declaration for the quota rows; a state with no entry stays neutral. */
	private static final Map<QuotaSummary.State, AccentColor> QUOTA_TONES = Map.of(
			QuotaSummary.State.WITHIN_LIMIT, AccentColor.SUCCESS,
			QuotaSummary.State.AT_LIMIT, AccentColor.WARNING,
			QuotaSummary.State.UNLIMITED, AccentColor.INFO,
			QuotaSummary.State.NOT_CONFIGURED, AccentColor.ERROR,
			QuotaSummary.State.UNREADABLE, AccentColor.ERROR);

	public TenantDetailView(TenantConsoleService service, TenantConsoleProperties properties) {
		this.service = service;
		this.properties = properties;
	}

	@Override
	public void beforeEnter(BeforeEnterEvent event) {
		if (!AccessPolicy.current().permits(AccessPolicy.key(TenantConsoleService.RESOURCE, AccessPolicy.READ))) {
			// The list is guarded by the same permission; a direct link must not be a way around it.
			event.forwardTo("");
			return;
		}
		super.beforeEnter(event);
	}

	@Override
	protected EntityDetailBuilder<TenantDetails> define() {
		return Components.entityDetail(TenantDetails.class)
				.masterList(master -> master
						.rows(service::fetch)
						.count(service::count)
						.positionOf(service::positionOf)
						.idOf(TenantDetails::getTenantId)
						.searchPrompt("Search by tenant name or ID…")
						.masterTitle("Tenants")
						.masterRow(tenant -> new MasterRow(display(tenant),
								tenant.getTenantId() + " · " + label(tenant.getPlan()),
								effectiveFeatures(tenant).size() + " features", null,
								label(tenant.getStatus()), tone(tenant)))
						.chips("All", null)
						.chips("Active", TenantConsoleFilter.status(TenantStatus.ACTIVE))
						.chips("Provisioning", TenantConsoleFilter.status(TenantStatus.PROVISIONING))
						.chips("Suspended", TenantConsoleFilter.status(TenantStatus.SUSPENDED))
						.chips("Deleted", TenantConsoleFilter.status(TenantStatus.DELETED)))
				.backLinkLabel("Tenants", TenantsListView.class)
				.entityLookup(service::findById)
				.initialEntity(service::findFirst)
				.detailContent(detail -> detail
						.breadcrumbPrefix(new BreadcrumbsItem("Tenants", TenantsListView.class))
						.header(tenant -> Components.materialHeader()
								.media(Components.avatar(display(tenant)).build())
								.headline(display(tenant))
								.subtitle(Components.span()
										.text(tenant.getTenantId() + " · " + label(tenant.getPlan()) + " plan").build())
								.tags(Components.statusBadge(label(tenant.getStatus()), tone(tenant)))
								.trailing()
								.build())
						.heroStrip(tenant -> Components.heroStrip().variant(HeroStrip.Variant.DARK).fullWidth()
								.cells(List.of(
										new HeroStrip.Cell("Plan", label(tenant.getPlan()), null, false,
												HeroStrip.ValueVariant.DEFAULT),
										new HeroStrip.Cell("Features",
												String.valueOf(effectiveFeatures(tenant).size()), "enabled",
												false, HeroStrip.ValueVariant.DEFAULT),
										new HeroStrip.Cell("Locale", text(tenant.getLocale()), null, false,
												HeroStrip.ValueVariant.DEFAULT),
										// A tenant that is still provisioning is flagged: it cannot sign in yet.
										new HeroStrip.Cell("Time zone", text(tenant.getTimezone()), null,
												tenant.getStatus() == TenantStatus.PROVISIONING,
												tenant.getStatus() == TenantStatus.PROVISIONING
														? HeroStrip.ValueVariant.ALERT
														: HeroStrip.ValueVariant.DEFAULT)))
								.build())
						.panel("Identity", TenantDetailView::identity)
						.panel("Plan & features", TenantDetailView::planAndFeatures)
						.panel("Preferences", TenantDetailView::preferences)
						.tab("Provisioning", this::provisioning)
						.tab("Offboarding", this::offboarding)
						.tab("Subscription", tenant -> service.planChangeSupported() || service.billingSupported(),
							this::subscription)
					.tab("Audit", tenant -> service.auditSupported(), this::audit)
					.tab("Quotas", tenant -> service.quotasSupported(), this::quotas)
						.tab("Features", TenantDetailView::features)
						.tab("Attributes", TenantDetailView::attributes)
						.on(PhoneDetailPresentation.<TenantDetails>builder()
								.tile(LucideIcon.PAUSE, "Suspend", tenant -> tenant.getStatus() == TenantStatus.ACTIVE,
										this::suspend)
								.tile(LucideIcon.PLAY, "Activate",
										tenant -> tenant.getStatus() == TenantStatus.SUSPENDED, this::activate)
								.tile(LucideIcon.ARROW_LEFT_RIGHT, "Change plan",
										tenant -> service.planChangeSupported()
												&& tenant.getStatus() != TenantStatus.DELETED,
										this::changePlan)
								.build())
						.on(DesktopDetailPresentation.<TenantDetails>builder().build()))
				.editFormDefinition(new TenantEditView(service).defineShared())
				.editFormMode(EntityFormMode.SHEET)
				.action(ActionType.PRIMARY, "Activate", LucideIcon.PLAY,
						tenant -> tenant.getStatus() == TenantStatus.SUSPENDED, this::activate)
				.action("Suspend", LucideIcon.PAUSE, tenant -> tenant.getStatus() == TenantStatus.ACTIVE,
						this::suspend)
				.action("Resume provisioning", LucideIcon.REFRESH_CW,
						tenant -> tenant.getStatus() == TenantStatus.PROVISIONING, this::resumeProvisioning)
				.action("Change plan", LucideIcon.ARROW_LEFT_RIGHT,
						tenant -> service.planChangeSupported() && tenant.getStatus() != TenantStatus.DELETED,
						this::changePlan)
				.action(ActionType.MENU, "Begin offboarding", LucideIcon.CIRCLE_STOP, this::canBeginOffboarding,
						this::beginOffboarding)
				.action(ActionType.MENU, "Resume termination", LucideIcon.CIRCLE_PLAY,
						this::isTerminating, this::resumeTermination)
				.action(ActionType.MENU, "Download export", LucideIcon.DOWNLOAD, this::hasExport,
						this::downloadExport)
				.action(ActionType.DESTRUCTIVE_MENU, "Terminate…", LucideIcon.TRASH, this::canTerminate,
						this::terminate);
	}

	// ── operator actions ─────────────────────────────────────────────────────────────────

	private void suspend(TenantDetails tenant) {
		SuspendTenantDialog.open(tenant, reason -> run(display(tenant) + " suspended",
				() -> service.suspend(tenant.getTenantId(), reason)));
	}

	private void activate(TenantDetails tenant) {
		run(display(tenant) + " activated", () -> service.activate(tenant.getTenantId()));
	}

	private void resumeProvisioning(TenantDetails tenant) {
		run(display(tenant) + " provisioned", () -> {
			TenantOnboardingResult result = service.resumeProvisioning(tenant.getTenantId());
			if (!result.success()) {
				throw new IllegalStateException(result.errorMessage());
			}
		});
	}

	private void beginOffboarding(TenantDetails tenant) {
		SuspendTenantDialog.openOffboarding(tenant, reason -> run(display(tenant) + " is being offboarded",
				() -> service.beginOffboarding(tenant.getTenantId(), reason)));
	}

	private void resumeTermination(TenantDetails tenant) {
		run("Termination of " + display(tenant) + " resumed", () -> {
			TenantLifecycleSnapshot snapshot = service.resumeTermination(tenant.getTenantId());
			if (snapshot.state() == OffboardingState.TERMINATING) {
				throw new IllegalStateException("Still waiting: " + text(snapshot.failure()));
			}
		});
	}

	private void changePlan(TenantDetails tenant) {
		ChangePlanDialog.open(tenant, service, outcome -> {
			String invoice = outcome.invoiceId() == null ? "" : " Invoice " + outcome.invoiceId() + " was raised.";
			notice(display(tenant) + " moved to " + label(outcome.plan()) + "." + invoice);
			UI.getCurrent().getPage().reload();
		});
	}

	private void terminate(TenantDetails tenant) {
		TerminateTenantDialog.open(tenant, service, request -> {
			TenantsListView.TenantLifecycleResult result = TenantsListView.terminate(service, request);
			TenantsListView.show(result);
			UI.getCurrent().getPage().reload();
		});
	}

	private void downloadExport(TenantDetails tenant) {
		Optional<TenantLifecycleSnapshot> snapshot = lifecycle(tenant);
		if (snapshot.isEmpty() || snapshot.get().exportPath() == null) {
			problem("No export was written for this tenant");
			return;
		}
		Optional<DownloadHandler> resource = service.exportResource(tenant.getTenantId(),
				snapshot.get().exportFormat(), Path.of(snapshot.get().exportPath()));
		if (resource.isEmpty()) {
			problem("The export is on the server at " + snapshot.get().exportPath()
					+ " — this application has no download hand-off.");
			return;
		}
		// A download handler serves the file as an attachment, so no download attribute is needed.
		Components.alertDialog()
				.title("Export of " + display(tenant))
				.description("The file was written when this tenant was terminated.")
				.bodyContent(new Anchor(resource.get(), "Download the export"))
				.withCancelButton(false)
				.confirmText("Done")
				.alertRole(false)
				.open();
	}

	// ── what the actions depend on ───────────────────────────────────────────────────────

	/**
	 * The recorded offboarding state. Each ask is one authorized read; the framework evaluates a
	 * visibility rule per action, so a detail screen costs a handful of them - acceptable for an
	 * operator console, and the alternative (caching) would show stale actions after a change.
	 */
	private Optional<TenantLifecycleSnapshot> lifecycle(TenantDetails tenant) {
		return service.lifecycle(tenant.getTenantId());
	}

	private boolean isTerminating(TenantDetails tenant) {
		return lifecycle(tenant).map(snapshot -> snapshot.state() == OffboardingState.TERMINATING).orElse(false);
	}

	private boolean canBeginOffboarding(TenantDetails tenant) {
		if (tenant.getStatus() == TenantStatus.DELETED || tenant.getStatus() == TenantStatus.PROVISIONING) {
			return false;
		}
		return lifecycle(tenant).map(snapshot -> snapshot.state() == OffboardingState.ACTIVE).orElse(true);
	}

	private boolean canTerminate(TenantDetails tenant) {
		if (tenant.getStatus() == TenantStatus.DELETED) {
			return false;
		}
		return lifecycle(tenant)
				.map(snapshot -> snapshot.state() == OffboardingState.ACTIVE
						|| snapshot.state() == OffboardingState.SUSPENDING)
				.orElse(true);
	}

	private boolean hasExport(TenantDetails tenant) {
		return lifecycle(tenant).map(snapshot -> snapshot.exportPath() != null).orElse(false);
	}

	// ── panels and tabs ──────────────────────────────────────────────────────────────────

	private static Component identity(TenantDetails tenant) {
		return Components.keyValueList().asFields()
				.addItem("Tenant ID", tenant.getTenantId())
				.addItem("Name", display(tenant))
				.addItem("Admin email", text(adminEmail(tenant)))
				.addItem("Theme", text(tenant.getTheme()))
				.addItem("Suspended because", text(tenant.getAttributes().get(TenantSuspensionAttributes.REASON)))
				.addItem("Suspended at", text(tenant.getAttributes().get(TenantSuspensionAttributes.AT)));
	}

	private static Component planAndFeatures(TenantDetails tenant) {
		return Components.keyValueList().asFields()
				.addItem("Plan", label(tenant.getPlan()))
				.addItem("Included in plan", text(String.join(", ", sorted(tenant.getPlan().defaultFeatures()))))
				.addItem("Granted to tenant", text(String.join(", ", sorted(tenant.getFeatures()))))
				.addItem("Effective", effectiveFeatures(tenant).size() + " features");
	}

	private static Component preferences(TenantDetails tenant) {
		return Components.keyValueList().asFields()
				.addItem("Locale", text(tenant.getLocale()))
				.addItem("Time zone", text(tenant.getTimezone()))
				.addItem("Status", label(tenant.getStatus()));
	}

	private Component provisioning(TenantDetails tenant) {
		KeyValueList list = Components.keyValueList();
		List<ProvisioningHistoryEntry> history = service.provisioningHistory(tenant.getTenantId());
		if (history.isEmpty()) {
			list.addItem("No history", "Nothing was recorded for this tenant");
			return list;
		}
		for (ProvisioningHistoryEntry entry : history) {
			list.addItem(entry.occurredAt() + " · " + entry.event(), text(entry.detail()));
		}
		return list;
	}

	private Component offboarding(TenantDetails tenant) {
		KeyValueList list = Components.keyValueList();
		Optional<TenantLifecycleSnapshot> recorded = lifecycle(tenant);
		if (recorded.isEmpty()) {
			list.addItem("No offboarding", "This tenant is operating normally");
			return list;
		}
		TenantLifecycleSnapshot snapshot = recorded.get();
		list.addItem("State", label(snapshot.state()));
		list.addItem("Stage", label(snapshot.stage()));
		list.addItem("Reason", text(snapshot.reason()));
		list.addItem("Disposition", label(snapshot.disposition()));
		list.addItem("Retention", snapshot.retention().toDays() + " days");
		list.addItem("Requested at", text(snapshot.requestedAt()));
		list.addItem("Suspended at", text(snapshot.suspendedAt()));
		list.addItem("Terminated at", text(snapshot.terminatedAt()));
		list.addItem("Purge after", text(snapshot.purgeAfter()));
		list.addItem("Export format", label(snapshot.exportFormat()));
		list.addItem("Export path", text(snapshot.exportPath()));
		list.addItem("Tombstoned", snapshot.tombstoned() ? "Yes" : "No");
		list.addItem("Failure", text(snapshot.failure()));
		// Each entry is "PHASE|timestamp|details", written so it survives the tenant's own data.
		for (String entry : service.evidence(tenant.getTenantId())) {
			String[] parts = entry.split("\\|", 3);
			list.addItem(parts[0] + " · " + (parts.length > 1 ? parts[1] : ""),
					parts.length > 2 ? parts[2] : "");
		}
		return list;
	}

	private Component audit(TenantDetails tenant) {
		return TenantAuditPanel.of(service, tenant, properties.getAuditPageSize());
	}

	/**
	 * What the tenant uses against the limits its plan sets, one row per registered quota.
	 *
	 * <p>Read-only: the limits come from the plan and the usage from the providers the application
	 * registered, so there is nothing here for an operator to change. A quota the platform could
	 * not evaluate is a row that says so, next to the ones that are fine.
	 */
	private Component quotas(TenantDetails tenant) {
		List<QuotaSummary> rows;
		try {
			rows = service.quotas(tenant.getTenantId());
		} catch (RuntimeException e) {
			problem(TenantsListView.message(e));
			return Components.keyValueList().addItem("Quotas", "They could not be read");
		}

		KeyValueList list = Components.keyValueList();
		if (rows.isEmpty()) {
			list.addItem("No quotas", "This application registered none");
		}
		for (QuotaSummary row : rows) {
			// The sentence and the state side by side, wrapping rather than scrolling: this block has
			// to read on a phone as well.
			list.addItem(row.getLabel(), Components.layout(Components.span().text(row.getDetail()).build(),
					Components.statusBadge(quotaLabel(row.state()), QUOTA_TONES.get(row.state())))
					.horizontal().spacing().wrap().build());
		}

		Panel panel = Components.detailPanel("Quotas")
				.details(Components.span().text(rows.size() + (rows.size() == 1 ? " quota" : " quotas")).build())
				.content(list)
				.build();

		return Components.layout(quotaNotice(), panel).vertical().spacing().fullWidth().build();
	}

	/** What this tab cannot show, said on the tab. */
	private static Component quotaNotice() {
		return Components.alert(Alert.Variant.INFO)
				.icon(LucideIcon.INFO.create())
				.title("What this shows")
				.description("The usage each quota reported just now, against the limit the tenant's plan sets. "
						+ "It is served from a short-lived cache, a quota with no usage provider reads zero, "
						+ "and a shared ledger can drift until the reconciliation job repairs it.")
				.build();
	}

	/** The state as an operator reads it; an enum name would show its underscores. */
	private static String quotaLabel(QuotaSummary.State state) {
		return switch (state) {
			case WITHIN_LIMIT -> "Within limit";
			case AT_LIMIT -> "At limit";
			case UNLIMITED -> "Unlimited";
			case NOT_CONFIGURED -> "Not configured";
			case UNREADABLE -> "Unreadable";
		};
	}

	/**
	 * What the tenant subscribes to, what it was billed, and the one action an operator may take
	 * here: cancelling the subscription. The invoices are paged in the database, so the panel shows
	 * one bounded page and says in its header how many there are.
	 */
	private Component subscription(TenantDetails tenant) {
		String tenantId = tenant.getTenantId();

		KeyValueList facts = Components.keyValueList().asFields();
		Optional<SubscriptionSummary> subscription = service.subscription(tenantId);
		if (subscription.isEmpty()) {
			facts.addItem("No subscription", "This tenant has none");
		} else {
			SubscriptionSummary summary = subscription.get();
			facts.addItem("Plan", label(summary.plan()));
			facts.addItem("Status", summary.status());
			facts.addItem("Period", text(summary.periodStart()) + " → " + text(summary.periodEnd()));
			facts.addItem("Trial ends", text(summary.trialEnd()));
			facts.addItem("Cancelled at", text(summary.cancelledAt()));
		}

		// The action belongs to the facts it changes, so it sits in their panel header - disabled
		// rather than absent when the platform would refuse it.
		Panel panel = Components.detailPanel("Subscription")
				.actions(Components.button().text("Cancel subscription").icon(LucideIcon.CIRCLE_X)
						.error()
						.enabled(subscription.isPresent() && cancellable(subscription.get()))
						.withClickListener(event -> confirmCancel(tenant)).build())
				.content(facts)
				.build();

		int pageSize = properties.getInvoicePageSize();
		long total = service.invoiceCount(tenantId);
		Span note = Components.span().text(total > pageSize
				? "Newest " + pageSize + " of " + total + " invoices"
				: total + (total == 1 ? " invoice" : " invoices")).build();

		// The type witness matters: without it the row loader's parameter is inferred as Object.
		DetailList<TenantDetails, InvoiceSummary> invoices = Components
				.<TenantDetails, InvoiceSummary>detailList("Invoices", InvoiceSummary.class,
						item -> invoices(item.getTenantId(), pageSize))
				.details(note)
				.column(InvoiceSummary::issuedAt, "Issued")
				.column(InvoiceSummary::invoiceId, "Invoice")
				.column(InvoiceSummary::status, "Status")
				.column(InvoiceSummary::amountDue, "Amount")
				.column(InvoiceSummary::currency, "Currency")
				.emptyState("No invoices", "Nothing was billed to this tenant.")
				.build();
		invoices.onItemSelected(tenant);

		return Components.layout(panel, invoices).vertical().spacing().fullWidth().build();
	}

	/** One page of invoices; a refusal is shown and the list is left empty. */
	private List<InvoiceSummary> invoices(String tenantId, int pageSize) {
		try {
			return service.invoices(tenantId, 0, pageSize);
		} catch (RuntimeException e) {
			problem(TenantsListView.message(e));
			return List.of();
		}
	}

	/**
	 * A cancelled or expired subscription is terminal: the platform refuses to move it again, so the
	 * action is not offered rather than offered and refused.
	 */
	private static boolean cancellable(SubscriptionSummary summary) {
		return !"CANCELLED".equals(summary.status()) && !"EXPIRED".equals(summary.status());
	}

	private void confirmCancel(TenantDetails tenant) {
		Components.alertDialog()
				.title("Cancel the subscription of " + display(tenant) + "?")
				.description("The tenant keeps access until the end of the period it has paid for. A cancelled "
						+ "subscription cannot be resumed: a new one has to be created.")
				.headerIcon(LucideIcon.TRIANGLE_ALERT.create(), Alert.Variant.DESTRUCTIVE)
				.variant(Alert.Variant.DESTRUCTIVE)
				.cancelText("Keep it")
				.confirmText("Cancel subscription")
				.onConfirm(() -> run(display(tenant) + " subscription cancelled",
						() -> service.cancelSubscription(tenant.getTenantId())))
				.open();
	}

	private static Component features(TenantDetails tenant) {
		KeyValueList list = Components.keyValueList();
		List<String> effective = effectiveFeatures(tenant);
		if (effective.isEmpty()) {
			list.addItem("No features", "The plan includes none and none were granted");
			return list;
		}
		for (String feature : effective) {
			list.addItem(feature, tenant.getPlan().includesFeature(feature) ? "Included in plan" : "Granted to tenant");
		}
		return list;
	}

	private static Component attributes(TenantDetails tenant) {
		KeyValueList list = Components.keyValueList();
		if (tenant.getAttributes().isEmpty()) {
			list.addItem("No attributes", "—");
			return list;
		}
		tenant.getAttributes().forEach((key, value) -> list.addItem(key, text(value)));
		return list;
	}

	private static List<String> sorted(java.util.Collection<String> values) {
		return values.stream().sorted().toList();
	}
}

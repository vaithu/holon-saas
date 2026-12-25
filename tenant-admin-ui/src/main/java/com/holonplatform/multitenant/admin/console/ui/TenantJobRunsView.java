package com.holonplatform.multitenant.admin.console.ui;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.holonplatform.multitenant.admin.console.JobRunSummary;
import com.holonplatform.multitenant.admin.console.TenantConsoleProperties;
import com.holonplatform.multitenant.admin.console.TenantConsoleService;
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
import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.breadcrumbs.BreadcrumbsItem;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.data.renderer.ComponentRenderer;
import com.vaadin.flow.router.PageTitle;

/**
 * The scheduled jobs screen: every job the platform ships, with the latest run it recorded.
 *
 * <p>The rows are a projection of what the platform recorded ({@link JobRunSummary}), so the screen
 * knows nothing about how a run is stored. The console service reads the recorder and refuses a
 * filter or a sort it cannot translate, so no column here is sortable and no filter is offered.
 *
 * <p>What the screen deliberately does not show is said on the screen: only the latest run of each
 * job is kept, and nothing records when a job runs next. A run that could not be read is reported
 * as such by the list itself - an empty list would mean "nothing ran", which is a different answer.
 */
@PageTitle("Scheduled jobs — Tenant console")
public final class TenantJobRunsView extends EntityListView<JobRunSummary> {

	/**
	 * One state-to-colour declaration for this screen. A job with no recorded run is deliberately
	 * absent: nothing is known about it, so it stays neutral rather than being coloured as a
	 * problem or as a success.
	 */
	private static final Map<String, AccentColor> STATE_TONES = Map.of(
			JobRunSummary.State.SUCCESS.name(), AccentColor.SUCCESS,
			JobRunSummary.State.PARTIAL.name(), AccentColor.WARNING,
			JobRunSummary.State.FAILED.name(), AccentColor.ERROR);

	private final TenantConsoleService service;
	private final TenantConsoleProperties properties;

	public TenantJobRunsView(TenantConsoleService service, TenantConsoleProperties properties) {
		this.service = service;
		this.properties = properties;
	}

	@Override
	protected EntityListBuilder<JobRunSummary> define() {
		return Components.entityList(JobRunSummary.class)
				.rows(service::jobRuns)
				.count(service::jobRunCount)
				.positionOf(service::jobRunPositionOf)
				.route(TenantJobRunsView.class)
				.title("Scheduled jobs")
				.accessRequires(AccessPolicy.key(TenantConsoleService.RESOURCE, AccessPolicy.READ),
						"The tenant console needs the tenants:READ permission.")
				// The service answers no filter at all: this screen declares none.
				.advancedFilters(false)
				.banner(this::banner)
				// A recorder that cannot be read must not look like a platform where nothing ran.
				.errorDetail(error -> "The recorded job runs could not be read: " + TenantsListView.message(error))
				.header(total -> Components.materialHeader()
						.breadcrumb(new BreadcrumbsItem("Scheduled jobs"))
						.headline("Scheduled jobs", Components.span().text(total + " jobs").build())
						.subtitle(Components.span().text("When each job last ran, and how it ended").build())
						.build())
				.statusTones(row -> row.state().name(), STATE_TONES)
				.on(DesktopListPresentation.<JobRunSummary>builder()
						.pageSize(properties.getPageSize())
						.columns("job", "state", "lastRun", "took", "items", "runs", "failedRuns", "skips", "detail")
						.columnHeader("job", "Job")
						.columnHeader("state", "Last outcome")
						.columnHeader("lastRun", "Last run")
						.columnHeader("took", "Took")
						.columnHeader("items", "Changed")
						.columnHeader("runs", "Runs")
						.columnHeader("failedRuns", "Not clean")
						.columnHeader("skips", "Skips")
						.columnHeader("detail", "What the last run said")
						.columnStyler(TenantJobRunsView::styleColumns)
						.build())
				.searchPrompt("Search by job, outcome or what it said…")
				.on(PhoneListPresentation.<JobRunSummary>builder()
						// The amount is how long the run took, not when it started: a full timestamp is wider than
						// the amount area and runs over the job's name, and phone styling is the framework's to
						// fix. The timestamp is on the line above instead.
						.row(row -> new PhoneRow(UIUtils.initials(row.getJob()), row.getJob(), phoneSubtitle(row),
								row.getTook(), null, stateLabel(row.state()), tone(row)))
						.build())
				.idOf(JobRunSummary::getJobName);
	}

	/**
	 * What the screen shows, and - when this deployment records nothing - that it knows nothing.
	 * The banner is read once when the screen is built, so a recorder that fails here still leaves
	 * the rows to report the failure in their own words.
	 */
	private Component banner() {
		boolean recorded;
		try {
			recorded = service.jobRunsRecorded();
		} catch (RuntimeException e) {
			recorded = true;
		}
		if (!recorded) {
			return Components.alert(Alert.Variant.WARNING)
					.icon(LucideIcon.TRIANGLE_ALERT.create())
					.title("Job runs are not recorded")
					.description("This deployment has no job-run store, so every job runs and nothing about it is "
							+ "remembered. The rows below are the jobs the platform ships; none of them has a "
							+ "recorded run, and this screen cannot tell you when any of them last ran.")
					.build();
		}
		return Components.alert(Alert.Variant.INFO)
				.icon(LucideIcon.INFO.create())
				.title("What this screen shows")
				.description("The latest run the platform recorded for each job, with how many times it ran and how "
						+ "often it did not start because another instance held its lock. It cannot show when a job "
						+ "runs next, or any run before the latest one: only the latest run per job is kept. A job "
						+ "that is switched off in this deployment has no recorded run.")
				.build();
	}

	/**
	 * The phone row's second line: when the job last ran, then what that run said. The timestamp comes
	 * first because the line is cut with an ellipsis, so the part an operator needs most is the part
	 * that survives the cut. A job with no run says only why nothing is known.
	 */
	private static String phoneSubtitle(JobRunSummary row) {
		if (JobRunSummary.State.NEVER_RAN == row.state()) {
			return row.getDetail();
		}
		return row.getLastRun() + " · " + row.getDetail();
	}

	private static AccentColor tone(JobRunSummary row) {
		return STATE_TONES.get(row.state().name());
	}

	/** The state as an operator reads it; an enum name would show its underscores. */
	private static String stateLabel(JobRunSummary.State state) {
		return switch (state) {
			case NEVER_RAN -> "No run recorded";
			case SUCCESS -> "Succeeded";
			case PARTIAL -> "Partial";
			case FAILED -> "Failed";
		};
	}

	private static void styleColumns(List<? extends Grid.Column<JobRunSummary>> columns) {
		// No column is sortable: the jobs are listed in the console's declared order and a sort is
		// refused, so a sortable header would offer an ordering that silently does not happen.
		// The counters are narrow on purpose: the room goes to what the run said, which is the column
		// an operator reads. The fixed widths add up to less than a desktop panel, so the last column
		// is never pushed off the screen.
		columns.forEach(column -> column.setWidth("90px").setFlexGrow(0).setSortable(false));
		column(columns, "job").ifPresent(column -> column.setWidth("200px").setFlexGrow(0)
				.setTooltipGenerator(JobRunSummary::getWhat));
		column(columns, "state").ifPresent(column -> column.setWidth("150px")
				.setRenderer(new ComponentRenderer<StatusBadge, JobRunSummary>(
						row -> Components.statusBadge(stateLabel(row.state()), tone(row)))));
		column(columns, "lastRun").ifPresent(column -> column.setWidth("185px"));
		column(columns, "took").ifPresent(column -> column.setWidth("90px"));
		column(columns, "items").ifPresent(column -> column.setWidth("90px"));
		column(columns, "runs").ifPresent(column -> column.setWidth("70px"));
		column(columns, "failedRuns").ifPresent(column -> column.setWidth("95px"));
		column(columns, "skips").ifPresent(column -> column.setWidth("70px"));
		// A cell that still does not fit says so in its tooltip rather than hiding the rest for good.
		column(columns, "detail").ifPresent(column -> column.setWidth("200px").setFlexGrow(1)
				.setTooltipGenerator(JobRunSummary::getDetail));
	}

	private static Optional<? extends Grid.Column<JobRunSummary>> column(
			List<? extends Grid.Column<JobRunSummary>> columns, String key) {
		return columns.stream().filter(column -> key.equals(column.getKey())).findFirst();
	}
}

package com.holonplatform.multitenant.admin.console.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.time.Instant;
import java.util.List;

import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.core.query.QuerySort;
import com.holonplatform.multitenant.admin.console.JobRunSummary;
import com.holonplatform.multitenant.admin.console.TenantConsoleAuthorizer;
import com.holonplatform.multitenant.admin.lifecycle.TenantLifecycleProperties;
import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingService;
import com.holonplatform.multitenant.admin.service.TenantAdminService;
import com.holonplatform.multitenant.job.JobRun;
import com.holonplatform.multitenant.job.JobRunRecorder;
import com.holonplatform.multitenant.job.JobRunState;
import com.holonplatform.multitenant.onboarding.TenantOnboardingService;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The jobs list the console service answers: which jobs it lists, what it says about a job with no
 * run, how a recorded run is shown, and the refusals that keep the screen from lying about what it
 * shows. The registry is not involved - the rows come from the platform's job-run recorder - so the
 * platform services are mocked and never touched.
 */
class TenantConsoleJobRunsTest {

	private static final Instant START = Instant.parse("2026-12-25T05:00:00Z");

	private final TenantConsoleAuthorizer authorizer = mock(TenantConsoleAuthorizer.class);

	/** A recorder that answers with what it was given, or fails the way an unreadable store does. */
	private static final class FakeRecorder implements JobRunRecorder {

		private final List<JobRunState> recorded;
		private final boolean persistent;
		private final RuntimeException failure;

		FakeRecorder(List<JobRunState> recorded, boolean persistent, RuntimeException failure) {
			this.recorded = recorded;
			this.persistent = persistent;
			this.failure = failure;
		}

		@Override
		public void record(JobRun run) {
			throw new UnsupportedOperationException("the console only reads");
		}

		@Override
		public void recordSkipped(String jobName, Instant at, String reason) {
			throw new UnsupportedOperationException("the console only reads");
		}

		@Override
		public List<JobRunState> latestRuns() {
			if (failure != null) {
				throw failure;
			}
			return recorded;
		}

		@Override
		public boolean isPersistent() {
			return persistent;
		}
	}

	private DefaultTenantConsoleService service(JobRunRecorder recorder) {
		return new DefaultTenantConsoleService(mock(EntityManager.class), mock(TenantAdminService.class),
				mock(TenantOnboardingService.class), mock(TenantOffboardingService.class),
				new TenantLifecycleProperties(), authorizer, null, null, null, null, null, recorder);
	}

	private static JobRunState recorded(String jobName) {
		return new JobRunState(jobName,
				JobRun.success(jobName, START, START.plusSeconds(2), 3, "purged 3 entries"), 5, 1, 2);
	}

	private static List<JobRunSummary> rows(DefaultTenantConsoleService service) {
		return service.jobRuns(0, 50, null, null, null).toList();
	}

	@Test
	@DisplayName("every job the platform ships is listed, in a declared order, with or without a run")
	void listsEveryKnownJob() {
		DefaultTenantConsoleService service = service(new FakeRecorder(List.of(recorded("audit.retention")), true, null));

		List<JobRunSummary> rows = rows(service);

		assertThat(rows).extracting(JobRunSummary::getJobName).containsExactly(
				"tenant.provisioning.reaper", "tenant.lifecycle.offboarding", "quota.reconciliation",
				"audit.retention", "billing.renewals", "billing.dunning", "billing.usage.reconciliation");
		assertThat(rows).extracting(JobRunSummary::getJob).contains("Stale provisioning reaper", "Audit retention",
				"Dunning");
		assertThat(rows).allSatisfy(row -> assertThat(row.getWhat()).isNotBlank());
		// The one job that ran says so; the others are listed with nothing known about them.
		assertThat(rows.get(3).state()).isEqualTo(JobRunSummary.State.SUCCESS);
		assertThat(rows.get(0).state()).isEqualTo(JobRunSummary.State.NEVER_RAN);
		assertThat(rows.get(0).getDetail()).contains("No run has been recorded");
	}

	@Test
	@DisplayName("a recorded run is shown with its outcome, counters and what it said")
	void showsARecordedRun() {
		DefaultTenantConsoleService service = service(new FakeRecorder(List.of(recorded("audit.retention")), true, null));

		JobRunSummary row = rows(service).get(3);

		assertThat(row.getLastRun()).isEqualTo("2026-12-25 05:00:00 UTC");
		assertThat(row.getTook()).isEqualTo("2.0 s");
		assertThat(row.getItems()).isEqualTo("3");
		assertThat(row.getDetail()).isEqualTo("purged 3 entries");
		assertThat(row.getRuns()).isEqualTo(5);
		assertThat(row.getFailedRuns()).isEqualTo(1);
		assertThat(row.getSkips()).isEqualTo(2);
	}

	@Test
	@DisplayName("a job the console does not know is listed under its lock name, never dropped")
	void listsAnUnknownJob() {
		DefaultTenantConsoleService service = service(new FakeRecorder(List.of(recorded("custom.sweep")), true, null));

		List<JobRunSummary> rows = rows(service);

		assertThat(rows).hasSize(8);
		JobRunSummary unknown = rows.get(7);
		assertThat(unknown.getJobName()).isEqualTo("custom.sweep");
		assertThat(unknown.getJob()).isEqualTo("custom.sweep");
		assertThat(unknown.getWhat()).contains("no description");
		assertThat(unknown.state()).isEqualTo(JobRunSummary.State.SUCCESS);
	}

	@Test
	@DisplayName("a deployment that records nothing says so on every row")
	void saysWhenNothingIsRecorded() {
		DefaultTenantConsoleService service = service(new FakeRecorder(List.of(), false, null));

		assertThat(service.jobRunsRecorded()).isFalse();
		assertThat(rows(service)).allSatisfy(row -> {
			assertThat(row.state()).isEqualTo(JobRunSummary.State.NEVER_RAN);
			assertThat(row.getDetail()).contains("not recorded in this deployment");
		});
	}

	@Test
	@DisplayName("a recorder that cannot be read is reported, never answered with an empty list")
	void reportsAnUnreadableRecorder() {
		DefaultTenantConsoleService service = service(
				new FakeRecorder(List.of(), true, new IllegalStateException("table missing")));

		assertThatThrownBy(() -> rows(service))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("The recorded job runs could not be read")
				.hasMessageContaining("table missing");
		assertThatThrownBy(() -> service.jobRunCount(null)).isInstanceOf(IllegalStateException.class);
	}

	@Test
	@DisplayName("a filter or a sort is refused: the screen declares neither")
	void refusesAFilterAndASort() {
		DefaultTenantConsoleService service = service(new FakeRecorder(List.of(), true, null));

		assertThatThrownBy(() -> service.jobRuns(0, 10, null, mock(QueryFilter.class), null))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("does not filter job runs");
		assertThatThrownBy(() -> service.jobRuns(0, 10, null, null, mock(QuerySort.class)))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("does not sort");
		assertThatThrownBy(() -> service.jobRunCount(mock(QueryFilter.class)))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	@DisplayName("a search narrows the list and never widens it")
	void searchNarrows() {
		DefaultTenantConsoleService service = service(new FakeRecorder(List.of(recorded("audit.retention")), true, null));

		assertThat(service.jobRuns(0, 50, "dunning", null, null)).hasSize(1);
		assertThat(service.jobRuns(0, 50, "DUNNING", null, null)).hasSize(1);
		// The detail of the one run that happened is searchable too.
		assertThat(service.jobRuns(0, 50, "purged 3", null, null)).hasSize(1);
		assertThat(service.jobRuns(0, 50, "no such job", null, null)).isEmpty();
		// The count is the whole list: the framework does not pass the search text to it.
		assertThat(service.jobRunCount(null)).isEqualTo(7);
	}

	@Test
	@DisplayName("paging, the count and the position of a row are answered from the same list")
	void pagesCountsAndPositions() {
		DefaultTenantConsoleService service = service(new FakeRecorder(List.of(), true, null));

		assertThat(service.jobRunCount(null)).isEqualTo(7);
		assertThat(service.jobRuns(2, 3, null, null, null)).hasSize(3);
		assertThat(service.jobRuns(2, 3, null, null, null).findFirst().orElseThrow().getJobName())
				.isEqualTo("quota.reconciliation");
		assertThat(service.jobRuns(7, 3, null, null, null)).isEmpty();
		assertThat(service.jobRuns(50, 3, null, null, null)).isEmpty();

		List<JobRunSummary> rows = rows(service);
		// The position is found by the job's stable name, not by identity: the rows are rebuilt on
		// every read, so the instance the screen holds is not the one this read builds.
		assertThat(service.jobRunPositionOf(rows.get(4), null, null, null)).isEqualTo(4);
		assertThat(service.jobRunPositionOf(JobRunSummary.neverRan("nope", "Nope", "Nothing", true), null, null, null))
				.isNull();
		assertThat(service.jobRunPositionOf(null, null, null, null)).isNull();
	}

	@Test
	@DisplayName("a page that asks for nothing, or for a negative offset, is refused")
	void refusesAnImpossiblePage() {
		DefaultTenantConsoleService service = service(new FakeRecorder(List.of(), true, null));

		assertThatThrownBy(() -> service.jobRuns(-1, 10, null, null, null))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> service.jobRuns(0, 0, null, null, null))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	@DisplayName("reading job runs asks the console authorizer first")
	void asksTheAuthorizerFirst() {
		DefaultTenantConsoleService service = service(new FakeRecorder(List.of(), true, null));

		rows(service);

		verify(authorizer).authorize(DefaultTenantConsoleService.READ);
	}
}

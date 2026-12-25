package com.holonplatform.multitenant.admin.console;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import com.holonplatform.multitenant.job.JobRun;
import com.holonplatform.multitenant.job.JobRunState;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * What a jobs row says: the outcome of the last recorded run, when it started, how long it took,
 * what it changed - and, for a job with no run, which of the two reasons nothing is known.
 */
class JobRunSummaryTest {

	private static final Instant START = Instant.parse("2026-12-25T05:00:00Z");

	private static JobRunState state(JobRun run, long runs, long failedRuns, long skips) {
		return new JobRunState(run.jobName(), run, runs, failedRuns, skips);
	}

	@Test
	@DisplayName("a recorded run is shown with its outcome, counters and what it said")
	void recordedRunIsShown() {
		JobRun run = JobRun.partial("quota.reconciliation", START, START.plusSeconds(90), 4,
				"corrected 4 counter(s); 1 unit(s) failed");

		JobRunSummary row = JobRunSummary.of("quota.reconciliation", "Quota reconciliation", "What it does",
				state(run, 7, 2, 3));

		assertThat(row.state()).isEqualTo(JobRunSummary.State.PARTIAL);
		assertThat(row.getState()).isEqualTo(JobRunSummary.State.PARTIAL);
		assertThat(row.getJobName()).isEqualTo("quota.reconciliation");
		assertThat(row.getJob()).isEqualTo("Quota reconciliation");
		assertThat(row.getLastRun()).isEqualTo("2026-12-25 05:00:00 UTC");
		assertThat(row.getTook()).isEqualTo("1 min 30 s");
		assertThat(row.getItems()).isEqualTo("4");
		assertThat(row.getDetail()).isEqualTo("corrected 4 counter(s); 1 unit(s) failed");
		assertThat(row.getRuns()).isEqualTo(7);
		assertThat(row.getFailedRuns()).isEqualTo(2);
		assertThat(row.getSkips()).isEqualTo(3);
	}

	@Test
	@DisplayName("how long a run took is read in the unit that fits it")
	void durationIsFormatted() {
		assertThat(tookOf(START, START.plusMillis(250))).isEqualTo("250 ms");
		assertThat(tookOf(START, START.plusMillis(1_500))).isEqualTo("1.5 s");
		assertThat(tookOf(START, START.plusSeconds(59))).isEqualTo("59.0 s");
		assertThat(tookOf(START, START.plusSeconds(3_725))).isEqualTo("62 min 5 s");
	}

	private static String tookOf(Instant start, Instant end) {
		return JobRunSummary.of("job", "Job", "What it does", state(JobRun.success("job", start, end, 0, ""), 1, 0, 0))
				.getTook();
	}

	@Test
	@DisplayName("a run that recorded no detail says so instead of showing an empty cell")
	void blankDetailIsSaid() {
		JobRunSummary row = JobRunSummary.of("job", "Job", "What it does",
				state(JobRun.success("job", START, START, 0, "  "), 1, 0, 0));

		assertThat(row.getDetail()).isEqualTo("The run recorded no detail.");
	}

	@Test
	@DisplayName("a job with no run is told apart from a job that was never looked at")
	void neverRanSaysWhyNothingIsKnown() {
		JobRunSummary recording = JobRunSummary.neverRan("job", "Job", "What it does", true);
		JobRunSummary notRecording = JobRunSummary.neverRan("job", "Job", "What it does", false);

		assertThat(recording.state()).isEqualTo(JobRunSummary.State.NEVER_RAN);
		assertThat(recording.getLastRun()).isEqualTo("—");
		assertThat(recording.getTook()).isEqualTo("—");
		assertThat(recording.getItems()).isEqualTo("—");
		assertThat(recording.getDetail()).contains("No run has been recorded");
		assertThat(recording.getRuns()).isZero();

		assertThat(notRecording.getDetail()).contains("not recorded in this deployment");
	}

	@Test
	@DisplayName("every outcome the platform records maps to a state of its own")
	void outcomesMapToStates() {
		assertThat(stateOf(JobRun.success("job", START, START, 0, ""))).isEqualTo(JobRunSummary.State.SUCCESS);
		assertThat(stateOf(JobRun.partial("job", START, START, 0, ""))).isEqualTo(JobRunSummary.State.PARTIAL);
		assertThat(stateOf(JobRun.failed("job", START, START, "boom"))).isEqualTo(JobRunSummary.State.FAILED);
	}

	private static JobRunSummary.State stateOf(JobRun run) {
		return JobRunSummary.of("job", "Job", "What it does", state(run, 1, 0, 0)).state();
	}
}

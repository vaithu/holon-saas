package com.holonplatform.multitenant.admin.console;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import com.holonplatform.multitenant.job.JobRun;
import com.holonplatform.multitenant.job.JobRunOutcome;
import com.holonplatform.multitenant.job.JobRunState;

/**
 * One scheduled job of the platform, with the latest run the platform recorded for it.
 *
 * <p>The platform records a job's stable lock name, when its last run started and ended, how it
 * ended and what it changed; the name an operator reads and the sentence describing the job are the
 * console's own. A job the platform has no run for is still listed: "no run was recorded" is an
 * answer an operator needs, and an empty screen would not give it.
 *
 * <h2>What it does not claim</h2>
 * <p>Only the latest run of each job is kept, so there is no history here, and nothing records when
 * a job will run next. A skip - the run did not start because another instance held the lock - is a
 * counter, not a run: it never replaces the last run that actually happened.
 *
 * <p>The bean getters are the columns a list may declare; {@link #state()} is what a row's tone is
 * decided from.
 */
public final class JobRunSummary {

	/** How the last recorded run ended, or that the platform has no run for the job. */
	public enum State {

		/** The platform has no run recorded for this job. */
		NEVER_RAN,

		/** The last run did everything it was asked to do. */
		SUCCESS,

		/** The last run completed with failures, or stopped before it had finished. */
		PARTIAL,

		/** The last run failed as a whole. */
		FAILED
	}

	private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'",
			Locale.ROOT);

	private final String jobName;
	private final String job;
	private final String what;
	private final State state;
	private final String lastRun;
	private final String took;
	private final String items;
	private final String detail;
	private final long runs;
	private final long failedRuns;
	private final long skips;

	private JobRunSummary(String jobName, String job, String what, State state, String lastRun, String took,
			String items, String detail, long runs, long failedRuns, long skips) {
		this.jobName = jobName;
		this.job = job;
		this.what = what;
		this.state = state;
		this.lastRun = lastRun;
		this.took = took;
		this.items = items;
		this.detail = detail;
		this.runs = runs;
		this.failedRuns = failedRuns;
		this.skips = skips;
	}

	/**
	 * A job the platform has no run for.
	 *
	 * @param recorded whether this deployment records job runs at all; a deployment that does not
	 *                 cannot say anything about the job, which is not the same as a job that never ran
	 */
	public static JobRunSummary neverRan(String jobName, String job, String what, boolean recorded) {
		return new JobRunSummary(jobName, job, what, State.NEVER_RAN, "—", "—", "—",
				recorded ? "No run has been recorded since this deployment started recording job runs."
						: "Job runs are not recorded in this deployment, so nothing is known about this job.",
				0L, 0L, 0L);
	}

	/** A job with the run the platform recorded for it. */
	public static JobRunSummary of(String jobName, String job, String what, JobRunState recorded) {
		JobRun run = recorded.lastRun();
		String detail = run.detail();
		return new JobRunSummary(jobName, job, what, stateOf(run.outcome()), WHEN.format(run.startedAt().atOffset(ZoneOffset.UTC)),
				took(run.duration()), Long.toString(run.items()),
				detail == null || detail.isBlank() ? "The run recorded no detail." : detail,
				recorded.runs(), recorded.failedRuns(), recorded.skips());
	}

	private static State stateOf(JobRunOutcome outcome) {
		return switch (outcome) {
			case SUCCESS -> State.SUCCESS;
			case PARTIAL -> State.PARTIAL;
			case FAILED -> State.FAILED;
		};
	}

	/** How long the run took, in the unit an operator reads it in. */
	private static String took(Duration duration) {
		long millis = duration.toMillis();
		if (millis < 1_000L) {
			return millis + " ms";
		}
		if (millis < 60_000L) {
			return String.format(Locale.ROOT, "%.1f s", millis / 1_000.0d);
		}
		return duration.toMinutes() + " min " + (duration.toSeconds() % 60L) + " s";
	}

	// ── the columns a list may declare ─────────────────────────────────────────────────────

	/** The job's stable name: the one its lock is taken under. */
	public String getJobName() {
		return jobName;
	}

	/** The name an operator reads. */
	public String getJob() {
		return job;
	}

	/** What the job does, in one sentence. */
	public String getWhat() {
		return what;
	}

	/** When the last run started, in UTC, or an em dash when no run was recorded. */
	public String getLastRun() {
		return lastRun;
	}

	/** How long the last run took, or an em dash when no run was recorded. */
	public String getTook() {
		return took;
	}

	/** How many units of work the last run changed, or an em dash when no run was recorded. */
	public String getItems() {
		return items;
	}

	/** What the last run said, or why nothing is known about this job. */
	public String getDetail() {
		return detail;
	}

	/** How many runs have been recorded. */
	public long getRuns() {
		return runs;
	}

	/** How many recorded runs did not complete cleanly. */
	public long getFailedRuns() {
		return failedRuns;
	}

	/** How many times the job did not start because another instance held its lock. */
	public long getSkips() {
		return skips;
	}

	public State getState() {
		return state;
	}

	// ── what a row's tone is decided from ──────────────────────────────────────────────────

	public State state() {
		return state;
	}

	@Override
	public String toString() {
		return "JobRunSummary[" + jobName + ", " + state + "]";
	}
}

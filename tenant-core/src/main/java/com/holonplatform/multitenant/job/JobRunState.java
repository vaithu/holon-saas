package com.holonplatform.multitenant.job;

import java.util.Objects;

/**
 * What the platform remembers about one job: its latest executed run and how often it has run.
 *
 * <p>Only the latest run is kept, deliberately: one row per job answers "did it run, when, and how
 * did it end" without a table that grows with every scheduled tick. A history of runs is not
 * recorded.
 *
 * @param jobName    the job's stable name
 * @param lastRun    the latest executed run; never null, because a row exists only once a run has
 *                   been recorded
 * @param runs       how many runs have been recorded
 * @param failedRuns how many of them did not complete cleanly ({@link JobRunOutcome#FAILED} or
 *                   {@link JobRunOutcome#PARTIAL})
 * @param skips      how many times the job did not start because its lock was held elsewhere
 *
 * @since 1.1.0
 */
public record JobRunState(String jobName, JobRun lastRun, long runs, long failedRuns, long skips) {

    public JobRunState {
        Objects.requireNonNull(jobName, "jobName must not be null");
        Objects.requireNonNull(lastRun, "lastRun must not be null");
        if (runs < 0 || failedRuns < 0 || skips < 0) {
            throw new IllegalArgumentException("counters must not be negative");
        }
    }
}

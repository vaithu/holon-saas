package com.holonplatform.multitenant.job;

import java.time.Instant;
import java.util.List;

/**
 * Where a scheduled job leaves word of what it did.
 *
 * <h2>Writing never breaks a job</h2>
 * <p>{@link #record(JobRun)} and {@link #recordSkipped(String, Instant, String)} never throw: a job
 * that has finished its work must not fail because the record of it could not be written. An
 * implementation logs that failure instead.
 *
 * <h2>Reading is honest</h2>
 * <p>{@link #latestRuns()} reports what was recorded and propagates a failure to read it, so a
 * screen can say that the runs could not be read rather than show an empty list that means
 * "nothing ran".
 *
 * @since 1.1.0
 */
public interface JobRunRecorder {

    /**
     * Records one executed run, replacing whatever was recorded before for that job.
     *
     * @param run the run; must not be null
     */
    void record(JobRun run);

    /**
     * Records that a job did not start because its lock was held elsewhere.
     *
     * <p>A skip never replaces the last executed run: in a multi-instance deployment the instance
     * that lost the lock would otherwise overwrite the record of the run another instance did.
     *
     * @param jobName the job's stable name; must not be null
     * @param at      when the run was attempted
     * @param reason  why it did not start, for the log
     */
    void recordSkipped(String jobName, Instant at, String reason);

    /**
     * The latest executed run of every job that has one, ordered by job name.
     *
     * @return the recorded state; empty when nothing was ever recorded
     * @throws RuntimeException when the recorded runs cannot be read
     */
    List<JobRunState> latestRuns();

    /**
     * Whether runs are actually persisted.
     *
     * @return {@code true} when a run written through {@link #record(JobRun)} can be read back
     */
    default boolean isPersistent() {
        return true;
    }

    /**
     * A recorder that keeps nothing: every job still runs, and nothing about it is remembered.
     *
     * @return the shared no-op recorder
     */
    static JobRunRecorder noop() {
        return NoOpJobRunRecorder.INSTANCE;
    }
}

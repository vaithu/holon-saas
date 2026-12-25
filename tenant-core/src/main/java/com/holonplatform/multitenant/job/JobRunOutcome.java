package com.holonplatform.multitenant.job;

/**
 * How one executed run of a scheduled job ended.
 *
 * <p>Only runs that actually started carry an outcome: a run that never began because the job lock
 * was held elsewhere is not a run, and is counted separately through
 * {@link JobRunRecorder#recordSkipped(String, java.time.Instant, String)}.
 *
 * @since 1.1.0
 */
public enum JobRunOutcome {

    /** Everything the job was asked to do was done. */
    SUCCESS,

    /** The run completed, but at least one unit of work failed; the rest was done. */
    PARTIAL,

    /** The run itself failed: nothing it was asked to do can be relied on. */
    FAILED
}

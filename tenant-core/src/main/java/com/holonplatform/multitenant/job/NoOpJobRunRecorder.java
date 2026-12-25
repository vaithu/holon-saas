package com.holonplatform.multitenant.job;

import java.time.Instant;
import java.util.List;

/**
 * The recorder an application gets when nothing can be persisted: no JPA persistence unit, or
 * recording turned off. Every job runs exactly as it would otherwise; only the record of it is
 * lost, and {@link #isPersistent()} says so.
 */
final class NoOpJobRunRecorder implements JobRunRecorder {

    static final NoOpJobRunRecorder INSTANCE = new NoOpJobRunRecorder();

    private NoOpJobRunRecorder() {
    }

    @Override
    public void record(JobRun run) {
        // Nothing is persisted, so there is nothing to write and nothing to fail on.
    }

    @Override
    public void recordSkipped(String jobName, Instant at, String reason) {
        // As above.
    }

    @Override
    public List<JobRunState> latestRuns() {
        return List.of();
    }

    @Override
    public boolean isPersistent() {
        return false;
    }
}

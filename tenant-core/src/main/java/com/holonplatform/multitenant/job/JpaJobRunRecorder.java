package com.holonplatform.multitenant.job;

import com.holonplatform.multitenant.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * {@link JobRunRecorder} over the platform-schema {@code tenant_job_run} table.
 *
 * <h2>Platform scope</h2>
 * <p>Every statement runs inside {@link TenantContext#callInPlatformScope(java.util.function.Supplier)}:
 * the table belongs to the platform schema, and a job may be bound to a tenant when it records.
 *
 * <h2>A write never breaks a job</h2>
 * <p>Recording happens after the work is done. A failure to write is logged and swallowed - a job
 * must not fail because the record of it could not be kept. Reading, by contrast, propagates: a
 * screen that cannot read the runs has to say so rather than show an empty list.
 *
 * @since 1.1.0
 */
public class JpaJobRunRecorder implements JobRunRecorder {

    private static final Logger log = LoggerFactory.getLogger(JpaJobRunRecorder.class);

    private final JobRunRepository repository;

    /**
     * @param repository repository over the platform-schema {@code tenant_job_run} table; must not
     *                   be null
     */
    public JpaJobRunRecorder(JobRunRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
    }

    @Override
    public void record(JobRun run) {
        Objects.requireNonNull(run, "run must not be null");
        try {
            TenantContext.callInPlatformScope(() -> {
                write(run);
                return null;
            });
        } catch (RuntimeException e) {
            log.warn("Could not record the run of job '{}': {}", run.jobName(), e.getMessage(), e);
        }
    }

    @Override
    public void recordSkipped(String jobName, Instant at, String reason) {
        Objects.requireNonNull(jobName, "jobName must not be null");
        try {
            TenantContext.callInPlatformScope(() -> repository.incrementSkips(jobName));
        } catch (RuntimeException e) {
            log.warn("Could not record that job '{}' was skipped: {}", jobName, e.getMessage(), e);
        }
    }

    @Override
    public List<JobRunState> latestRuns() {
        return TenantContext.callInPlatformScope(() -> repository.findAllRuns().stream()
                .map(JpaJobRunRecorder::toState)
                .toList());
    }

    private void write(JobRun run) {
        String detail = truncate(run.detail());
        // A run that did not complete cleanly is counted as a failed run: PARTIAL means some unit
        // of work threw, which an operator has to see even though the sweep itself finished.
        int failed = run.outcome() == JobRunOutcome.SUCCESS ? 0 : 1;
        Instant updatedAt = Instant.now();
        String outcome = run.outcome().name();

        if (repository.updateRun(run.jobName(), run.startedAt(), run.finishedAt(), outcome, run.items(), detail,
                failed, updatedAt) == 0) {
            try {
                repository.insertRun(run.jobName(), run.startedAt(), run.finishedAt(), outcome, run.items(), detail,
                        failed, updatedAt);
            } catch (DataIntegrityViolationException anotherInstanceWroteFirst) {
                // Two instances recorded the first run of the same job at the same moment: the row
                // now exists, so the update that lost the race is applied to it.
                repository.updateRun(run.jobName(), run.startedAt(), run.finishedAt(), outcome, run.items(), detail,
                        failed, updatedAt);
            }
        }
    }

    private static JobRunState toState(JobRunEntity entity) {
        JobRun run = new JobRun(entity.getJobName(), entity.getStartedAt(), entity.getFinishedAt(),
                JobRunOutcome.valueOf(entity.getOutcome()), entity.getItems(),
                entity.getDetail() == null ? "" : entity.getDetail());
        return new JobRunState(entity.getJobName(), run, entity.getRuns(), entity.getFailedRuns(),
                entity.getSkips());
    }

    /** The column holds a bounded sentence: a longer one is cut, never rejected. */
    private static String truncate(String detail) {
        if (detail == null) {
            return "";
        }
        return detail.length() <= JobRunEntity.DETAIL_LENGTH ? detail
                : detail.substring(0, JobRunEntity.DETAIL_LENGTH);
    }
}

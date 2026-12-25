package com.holonplatform.multitenant.job;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * One executed run of a scheduled job: when it started, when it ended, how it ended and what it
 * changed.
 *
 * <p>Instances are immutable and validated, so a job cannot record a run that never happened (a
 * finish before its start) or a negative count.
 *
 * @param jobName    the job's stable name - the same one its {@link JobLock} is taken under
 * @param startedAt  when the run began
 * @param finishedAt when the run ended; never before {@code startedAt}
 * @param outcome    how it ended
 * @param items      how many units of work the run changed (tenants, counters, invoices, entries);
 *                   zero when the job has nothing to count, or changed nothing
 * @param detail     what an operator should read about this run; never null, may be empty
 *
 * @since 1.1.0
 */
public record JobRun(String jobName, Instant startedAt, Instant finishedAt, JobRunOutcome outcome, long items,
        String detail) {

    public JobRun {
        Objects.requireNonNull(jobName, "jobName must not be null");
        Objects.requireNonNull(startedAt, "startedAt must not be null");
        Objects.requireNonNull(finishedAt, "finishedAt must not be null");
        Objects.requireNonNull(outcome, "outcome must not be null");
        if (jobName.isBlank()) {
            throw new IllegalArgumentException("jobName must not be blank");
        }
        if (finishedAt.isBefore(startedAt)) {
            throw new IllegalArgumentException("finishedAt must not be before startedAt");
        }
        if (items < 0) {
            throw new IllegalArgumentException("items must not be negative");
        }
        detail = detail == null ? "" : detail;
    }

    /** A run that did everything it was asked to do. */
    public static JobRun success(String jobName, Instant startedAt, Instant finishedAt, long items, String detail) {
        return new JobRun(jobName, startedAt, finishedAt, JobRunOutcome.SUCCESS, items, detail);
    }

    /** A run that completed with at least one unit of work failing; {@code detail} says how many. */
    public static JobRun partial(String jobName, Instant startedAt, Instant finishedAt, long items, String detail) {
        return new JobRun(jobName, startedAt, finishedAt, JobRunOutcome.PARTIAL, items, detail);
    }

    /** A run that failed as a whole; {@code failure} is what an operator should read. */
    public static JobRun failed(String jobName, Instant startedAt, Instant finishedAt, String failure) {
        return new JobRun(jobName, startedAt, finishedAt, JobRunOutcome.FAILED, 0L, failure);
    }

    /**
     * A run that failed as a whole; the detail is what {@code cause} says, or its type when it
     * says nothing (a {@code NullPointerException} with no message still has to be readable).
     */
    public static JobRun failed(String jobName, Instant startedAt, Instant finishedAt, Throwable cause) {
        Objects.requireNonNull(cause, "cause must not be null");
        String message = cause.getMessage();
        return failed(jobName, startedAt, finishedAt,
                message == null || message.isBlank() ? cause.getClass().getSimpleName() : message);
    }

    /** How long the run took. */
    public Duration duration() {
        return Duration.between(startedAt, finishedAt);
    }
}

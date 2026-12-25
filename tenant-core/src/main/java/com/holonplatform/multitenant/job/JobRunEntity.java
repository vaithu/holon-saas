package com.holonplatform.multitenant.job;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Objects;

/**
 * JPA mapping of the platform-schema {@code tenant_job_run} row: one row per job, holding its latest
 * executed run and its counters.
 *
 * <h2>Table ownership</h2>
 * <p>The table belongs to the <strong>platform</strong> schema, never to a tenant schema - the jobs
 * it describes run across tenants. Deployments create it through their own platform-schema
 * migration; the framework issues no DDL for it:
 * <pre>{@code
 * CREATE TABLE tenant_job_run (
 *     job_name    VARCHAR(255) NOT NULL PRIMARY KEY,
 *     started_at  TIMESTAMP    NOT NULL,
 *     finished_at TIMESTAMP    NOT NULL,
 *     outcome     VARCHAR(32)  NOT NULL,
 *     items       BIGINT       NOT NULL,
 *     detail      VARCHAR(1000),
 *     runs        BIGINT       NOT NULL,
 *     failed_runs BIGINT       NOT NULL,
 *     skips       BIGINT       NOT NULL,
 *     updated_at  TIMESTAMP    NOT NULL
 * );
 * }</pre>
 *
 * <h2>Why the entity name is the lower-cased class name</h2>
 * <p>Hibernate registers an entity only under the name declared on it, while Holon's bean datastore
 * builds its query root from the lower-cased simple class name. Declaring {@code jobrunentity}
 * keeps both paths resolving the same entity; a prefixed name would make the bean path fail with
 * {@code UnknownEntityException: Could not resolve root entity}.
 *
 * @since 1.1.0
 */
@Entity(name = "jobrunentity")
@Table(name = "tenant_job_run")
public class JobRunEntity {

    /** Name of the job-run table in the platform schema. */
    public static final String TABLE_NAME = "tenant_job_run";

    /** Longest detail the column holds; a longer one is cut by the recorder, not rejected. */
    public static final int DETAIL_LENGTH = 1000;

    @Id
    @Column(name = "job_name", nullable = false, length = 255)
    private String jobName;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "finished_at", nullable = false)
    private Instant finishedAt;

    @Column(name = "outcome", nullable = false, length = 32)
    private String outcome;

    @Column(name = "items", nullable = false)
    private long items;

    @Column(name = "detail", length = DETAIL_LENGTH)
    private String detail;

    @Column(name = "runs", nullable = false)
    private long runs;

    @Column(name = "failed_runs", nullable = false)
    private long failedRuns;

    @Column(name = "skips", nullable = false)
    private long skips;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** JPA / Holon Datastore required no-arg constructor (must be public). */
    public JobRunEntity() {
    }

    public JobRunEntity(String jobName, Instant startedAt, Instant finishedAt, String outcome, long items,
            String detail, long runs, long failedRuns, long skips, Instant updatedAt) {
        this.jobName = Objects.requireNonNull(jobName, "jobName must not be null");
        this.startedAt = startedAt;
        this.finishedAt = finishedAt;
        this.outcome = outcome;
        this.items = items;
        this.detail = detail;
        this.runs = runs;
        this.failedRuns = failedRuns;
        this.skips = skips;
        this.updatedAt = updatedAt;
    }

    public String getJobName() {
        return jobName;
    }

    public void setJobName(String jobName) {
        this.jobName = jobName;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public void setStartedAt(Instant startedAt) {
        this.startedAt = startedAt;
    }

    public Instant getFinishedAt() {
        return finishedAt;
    }

    public void setFinishedAt(Instant finishedAt) {
        this.finishedAt = finishedAt;
    }

    public String getOutcome() {
        return outcome;
    }

    public void setOutcome(String outcome) {
        this.outcome = outcome;
    }

    public long getItems() {
        return items;
    }

    public void setItems(long items) {
        this.items = items;
    }

    public String getDetail() {
        return detail;
    }

    public void setDetail(String detail) {
        this.detail = detail;
    }

    public long getRuns() {
        return runs;
    }

    public void setRuns(long runs) {
        this.runs = runs;
    }

    public long getFailedRuns() {
        return failedRuns;
    }

    public void setFailedRuns(long failedRuns) {
        this.failedRuns = failedRuns;
    }

    public long getSkips() {
        return skips;
    }

    public void setSkips(long skips) {
        this.skips = skips;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }
}

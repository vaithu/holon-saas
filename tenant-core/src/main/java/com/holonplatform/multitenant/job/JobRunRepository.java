package com.holonplatform.multitenant.job;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * Spring Data JPA repository for the platform-schema {@code tenant_job_run} table.
 *
 * <h2>Why the writes are single statements</h2>
 * <p>A job records its run from whatever transaction it happens to be in - often none, and
 * sometimes one that is about to roll back. Each write therefore owns a {@code REQUIRES_NEW}
 * transaction and is one statement: the counter arithmetic ({@code runs + 1}) is evaluated by the
 * database, so two instances recording a run of the same job cannot lose each other's count.
 *
 * <h2>Why the first write is an update, then an insert</h2>
 * <p>Every job but the very first run of its life already has a row, so the common path is one
 * {@code UPDATE}. An {@code INSERT} follows only when the update matched nothing; the primary key
 * on {@code job_name} rejects a second insert of the same job, which the recorder turns back into
 * an update.
 *
 * @since 1.1.0
 */
public interface JobRunRepository extends JpaRepository<JobRunEntity, String> {

    /**
     * Replaces the latest run of a job and advances its counters.
     *
     * @param failed 1 when the run did not complete cleanly, 0 otherwise
     * @return 1 when the job already had a row, 0 when it has none yet
     */
    @Modifying
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query(value = "UPDATE tenant_job_run SET started_at = :startedAt, finished_at = :finishedAt, "
            + "outcome = :outcome, items = :items, detail = :detail, runs = runs + 1, "
            + "failed_runs = failed_runs + :failed, updated_at = :updatedAt WHERE job_name = :jobName",
            nativeQuery = true)
    int updateRun(@Param("jobName") String jobName,
                  @Param("startedAt") Instant startedAt,
                  @Param("finishedAt") Instant finishedAt,
                  @Param("outcome") String outcome,
                  @Param("items") long items,
                  @Param("detail") String detail,
                  @Param("failed") int failed,
                  @Param("updatedAt") Instant updatedAt);

    /**
     * Writes the first run of a job. The primary key rejects a second insert of the same job.
     *
     * @return the number of inserted rows (always 1 on success)
     */
    @Modifying
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query(value = "INSERT INTO tenant_job_run (job_name, started_at, finished_at, outcome, items, detail, "
            + "runs, failed_runs, skips, updated_at) "
            + "VALUES (:jobName, :startedAt, :finishedAt, :outcome, :items, :detail, 1, :failed, 0, :updatedAt)",
            nativeQuery = true)
    int insertRun(@Param("jobName") String jobName,
                  @Param("startedAt") Instant startedAt,
                  @Param("finishedAt") Instant finishedAt,
                  @Param("outcome") String outcome,
                  @Param("items") long items,
                  @Param("detail") String detail,
                  @Param("failed") int failed,
                  @Param("updatedAt") Instant updatedAt);

    /**
     * Counts a run that never started. It updates an existing row only: a job that has never run
     * has no row, and a skip must not create one that would claim a run happened.
     *
     * @return 1 when the job had a row, 0 otherwise
     */
    @Modifying
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query(value = "UPDATE tenant_job_run SET skips = skips + 1 WHERE job_name = :jobName", nativeQuery = true)
    int incrementSkips(@Param("jobName") String jobName);

    /** Every recorded job, ordered by name. */
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    @Query("SELECT j FROM jobrunentity j ORDER BY j.jobName")
    List<JobRunEntity> findAllRuns();
}

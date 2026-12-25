package com.holonplatform.multitenant.job;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The value objects a job records: a run cannot describe something that did not happen.
 */
class JobRunTest {

    private static final String JOB = "billing.renewals";
    private static final Instant START = Instant.parse("2026-12-24T10:00:00Z");

    @Test
    @DisplayName("a successful run keeps what it changed and how long it took")
    void successCarriesItemsAndDuration() {
        JobRun run = JobRun.success(JOB, START, START.plusSeconds(90), 4, "renewed 4");

        assertThat(run.outcome()).isEqualTo(JobRunOutcome.SUCCESS);
        assertThat(run.items()).isEqualTo(4);
        assertThat(run.detail()).isEqualTo("renewed 4");
        assertThat(run.duration()).isEqualTo(Duration.ofSeconds(90));
    }

    @Test
    @DisplayName("a partial run and a failed run say so, and a failure counts nothing")
    void partialAndFailedRuns() {
        JobRun partial = JobRun.partial(JOB, START, START.plusSeconds(1), 2, "2 tenants failed");
        JobRun failed = JobRun.failed(JOB, START, START.plusSeconds(1), "database down");

        assertThat(partial.outcome()).isEqualTo(JobRunOutcome.PARTIAL);
        assertThat(partial.items()).isEqualTo(2);
        assertThat(failed.outcome()).isEqualTo(JobRunOutcome.FAILED);
        assertThat(failed.items()).isZero();
        assertThat(failed.detail()).isEqualTo("database down");
    }

    @Test
    @DisplayName("a run that ended before it started is refused")
    void finishBeforeStartIsRefused() {
        assertThatThrownBy(() -> JobRun.success(JOB, START, START.minusSeconds(1), 0, ""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("finishedAt");
    }

    @Test
    @DisplayName("a run needs a name, an outcome and a non-negative count")
    void requiredValuesAreChecked() {
        assertThatThrownBy(() -> JobRun.success(null, START, START, 0, ""))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> JobRun.success("  ", START, START, 0, ""))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new JobRun(JOB, START, START, null, 0, ""))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> JobRun.success(JOB, START, START, -1, ""))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("a missing detail reads as an empty one, never as null")
    void nullDetailBecomesEmpty() {
        assertThat(JobRun.success(JOB, START, START, 0, null).detail()).isEmpty();
    }

    @Test
    @DisplayName("a failed run says what the cause says, or names the cause when it says nothing")
    void failedFromThrowable() {
        JobRun withMessage = JobRun.failed(JOB, START, START, new IllegalStateException("schema missing"));
        assertThat(withMessage.outcome()).isEqualTo(JobRunOutcome.FAILED);
        assertThat(withMessage.items()).isZero();
        assertThat(withMessage.detail()).isEqualTo("schema missing");

        assertThat(JobRun.failed(JOB, START, START, new NullPointerException()).detail())
                .isEqualTo("NullPointerException");
        assertThat(JobRun.failed(JOB, START, START, new IllegalStateException("   ")).detail())
                .isEqualTo("IllegalStateException");
        assertThatThrownBy(() -> JobRun.failed(JOB, START, START, (Throwable) null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("the state of a job needs its last run and non-negative counters")
    void stateIsValidated() {
        JobRun run = JobRun.success(JOB, START, START, 0, "");

        assertThatThrownBy(() -> new JobRunState(JOB, null, 1, 0, 0)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new JobRunState(JOB, run, -1, 0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new JobRunState(JOB, run, 3, 1, 2).runs()).isEqualTo(3);
    }
}

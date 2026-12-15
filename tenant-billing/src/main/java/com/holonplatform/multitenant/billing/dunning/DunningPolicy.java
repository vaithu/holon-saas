package com.holonplatform.multitenant.billing.dunning;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * Retry and grace schedule for dunning.
 *
 * <p>{@code retrySchedule} holds the offsets from one failed attempt to the next retry. With
 * {@code [1d, 3d, 5d]} the initial failure schedules a retry in one day; if that fails a second
 * retry is scheduled three days later; if that fails a third five days later; if that fails the
 * case enters grace for {@code gracePeriod} and is then suspended.
 *
 * @param retrySchedule delays between payment retries (may be empty); offsets must be positive
 * @param gracePeriod   how long the subscription stays {@code PAST_DUE} after retries are
 *                      exhausted before suspension; must be positive
 */
public record DunningPolicy(List<Duration> retrySchedule, Duration gracePeriod) {

    public DunningPolicy {
        Objects.requireNonNull(retrySchedule, "retrySchedule must not be null");
        List<Duration> copy = List.copyOf(retrySchedule);
        for (Duration delay : copy) {
            if (delay == null || delay.isZero() || delay.isNegative()) {
                throw new IllegalArgumentException("retrySchedule delays must be positive");
            }
        }
        Objects.requireNonNull(gracePeriod, "gracePeriod must not be null");
        if (gracePeriod.isZero() || gracePeriod.isNegative()) {
            throw new IllegalArgumentException("gracePeriod must be positive");
        }
        retrySchedule = copy;
    }

    /** Default schedule: retry after 1, 3 and 5 days, then 7 days of grace. */
    public static DunningPolicy defaults() {
        return new DunningPolicy(
                List.of(Duration.ofDays(1), Duration.ofDays(3), Duration.ofDays(5)),
                Duration.ofDays(7));
    }
}

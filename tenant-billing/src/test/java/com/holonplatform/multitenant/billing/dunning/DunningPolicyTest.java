package com.holonplatform.multitenant.billing.dunning;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

/**
 * Unit tests for {@link DunningPolicy}.
 *
 * <p>The policy is the boundary between "retry a few times" and "suspend the tenant": a zero or
 * negative delay would retry in a tight loop, and a non-positive grace period would suspend
 * immediately. Both are rejected at construction rather than misbehaving at runtime.
 */
class DunningPolicyTest {

    @Test
    @DisplayName("the default schedule retries after 1, 3 and 5 days then grants 7 days of grace")
    void defaults_hasExpectedSchedule() {
        DunningPolicy policy = DunningPolicy.defaults();

        assertThat(policy.retrySchedule())
                .containsExactly(Duration.ofDays(1), Duration.ofDays(3), Duration.ofDays(5));
        assertThat(policy.gracePeriod()).isEqualTo(Duration.ofDays(7));
    }

    @Test
    @DisplayName("an empty retry schedule is allowed: straight to grace after the first failure")
    void constructor_allowsEmptyRetrySchedule() {
        DunningPolicy policy = new DunningPolicy(List.of(), Duration.ofDays(3));

        assertThat(policy.retrySchedule()).isEmpty();
        assertThat(policy.gracePeriod()).isEqualTo(Duration.ofDays(3));
    }

    @Test
    @DisplayName("rejects zero or negative retry delays")
    void constructor_rejectsNonPositiveRetryDelays() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new DunningPolicy(List.of(Duration.ZERO), Duration.ofDays(1)))
                .withMessageContaining("positive");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new DunningPolicy(List.of(Duration.ofDays(1), Duration.ofSeconds(-1)),
                        Duration.ofDays(1)))
                .withMessageContaining("positive");
    }

    @Test
    @DisplayName("rejects a zero or negative grace period")
    void constructor_rejectsNonPositiveGracePeriod() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new DunningPolicy(List.of(), Duration.ZERO))
                .withMessageContaining("positive");
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new DunningPolicy(List.of(), Duration.ofDays(-1)))
                .withMessageContaining("positive");
    }

    @Test
    @DisplayName("fails on null schedule or grace period")
    void constructor_rejectsNulls() {
        assertThatNullPointerException()
                .isThrownBy(() -> new DunningPolicy(null, Duration.ofDays(1)));
        assertThatNullPointerException()
                .isThrownBy(() -> new DunningPolicy(List.of(), null));
    }

    @Test
    @DisplayName("the schedule is defensively copied")
    void constructor_copiesRetrySchedule() {
        java.util.ArrayList<Duration> mutable = new java.util.ArrayList<>(List.of(Duration.ofDays(1)));
        DunningPolicy policy = new DunningPolicy(mutable, Duration.ofDays(2));
        mutable.add(Duration.ofDays(9));

        assertThat(policy.retrySchedule()).containsExactly(Duration.ofDays(1));
    }
}

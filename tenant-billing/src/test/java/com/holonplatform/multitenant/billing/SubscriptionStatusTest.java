package com.holonplatform.multitenant.billing;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;

/**
 * Tests for the {@link SubscriptionStatus} transition table.
 */
class SubscriptionStatusTest {

    @Test
    @DisplayName("EXPIRED is terminal — nothing transitions out of it")
    void expiredIsTerminal() {
        assertThat(SubscriptionStatus.EXPIRED.isTerminal()).isTrue();
        for (SubscriptionStatus target : SubscriptionStatus.values()) {
            if (target == SubscriptionStatus.EXPIRED) {
                assertThat(SubscriptionStatus.EXPIRED.canTransitionTo(target)).isTrue(); // idempotent
            } else {
                assertThat(SubscriptionStatus.EXPIRED.canTransitionTo(target))
                        .as("EXPIRED -> %s must be rejected", target)
                        .isFalse();
            }
        }
    }

    @Test
    @DisplayName("CANCELLED cannot be resurrected, only allowed to expire")
    void cancelledIsNotResurrected() {
        assertThat(SubscriptionStatus.CANCELLED.canTransitionTo(SubscriptionStatus.ACTIVE)).isFalse();
        assertThat(SubscriptionStatus.CANCELLED.canTransitionTo(SubscriptionStatus.TRIALING)).isFalse();
        assertThat(SubscriptionStatus.CANCELLED.canTransitionTo(SubscriptionStatus.PAST_DUE)).isFalse();
        assertThat(SubscriptionStatus.CANCELLED.canTransitionTo(SubscriptionStatus.EXPIRED)).isTrue();
        assertThat(SubscriptionStatus.CANCELLED.canTransitionTo(SubscriptionStatus.CANCELLED)).isTrue();
    }

    @Test
    @DisplayName("a live subscription can be cancelled or expire, and can go back and forth with PAST_DUE")
    void liveTransitions() {
        assertThat(SubscriptionStatus.ACTIVE.canTransitionTo(SubscriptionStatus.CANCELLED)).isTrue();
        assertThat(SubscriptionStatus.ACTIVE.canTransitionTo(SubscriptionStatus.PAST_DUE)).isTrue();
        assertThat(SubscriptionStatus.ACTIVE.canTransitionTo(SubscriptionStatus.EXPIRED)).isTrue();
        assertThat(SubscriptionStatus.PAST_DUE.canTransitionTo(SubscriptionStatus.ACTIVE)).isTrue();
        assertThat(SubscriptionStatus.TRIALING.canTransitionTo(SubscriptionStatus.ACTIVE)).isTrue();
        // PAST_DUE -> TRIALING would roll a paying customer back into a trial
        assertThat(SubscriptionStatus.PAST_DUE.canTransitionTo(SubscriptionStatus.TRIALING)).isFalse();
        assertThat(SubscriptionStatus.ACTIVE.canTransitionTo(SubscriptionStatus.TRIALING)).isFalse();
    }

    @Test
    @DisplayName("a null target is always rejected")
    void nullTargetIsRejected() {
        for (SubscriptionStatus status : SubscriptionStatus.values()) {
            assertThat(status.canTransitionTo(null)).isFalse();
        }
    }

    @Test
    @DisplayName("only a live subscription may change plan")
    void canChangePlan() {
        assertThat(SubscriptionStatus.TRIALING.canChangePlan()).isTrue();
        assertThat(SubscriptionStatus.ACTIVE.canChangePlan()).isTrue();
        assertThat(SubscriptionStatus.PAST_DUE.canChangePlan()).isTrue();
        assertThat(SubscriptionStatus.CANCELLED.canChangePlan()).isFalse();
        assertThat(SubscriptionStatus.EXPIRED.canChangePlan()).isFalse();
    }

    @Test
    @DisplayName("accessibility matches the documented states")
    void accessibility() {
        assertThat(SubscriptionStatus.TRIALING.isAccessible()).isTrue();
        assertThat(SubscriptionStatus.ACTIVE.isAccessible()).isTrue();
        assertThat(SubscriptionStatus.PAST_DUE.isAccessible()).isTrue();
        assertThat(SubscriptionStatus.CANCELLED.isAccessible()).isTrue();
        assertThat(SubscriptionStatus.EXPIRED.isAccessible()).isFalse();
    }
}

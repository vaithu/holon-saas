package com.holonplatform.multitenant.billing;

/**
 * Processing status of a persisted webhook event (the idempotency/dedup record).
 *
 * <p>There is deliberately no {@code FAILED} value: a failed handling attempt deletes its dedup
 * row so the provider's retry can be processed again. Keeping a permanent failed row would make
 * a replay look like a duplicate and strand the event.
 */
public enum WebhookEventStatus {

    /** Event was accepted and its side effects were applied. */
    PROCESSED,

    /** Event was older than an already-applied event for the same resource; recorded, not applied. */
    IGNORED_STALE
}

package com.holonplatform.multitenant.billing.webhook;

/**
 * Outcome of handling one inbound webhook request. Kept as a small enum so an HTTP endpoint can
 * map outcomes to status codes without catching exceptions for expected refusals.
 */
public enum WebhookOutcome {

    /** Event verified, recorded and its state changes applied. */
    PROCESSED,

    /** Event id was already recorded; nothing was changed. */
    DUPLICATE,

    /** Event was recorded but its occurrence time is older than an already-applied event. */
    IGNORED_STALE,

    /** Signature verification failed; nothing was parsed or recorded. */
    REFUSED_UNVERIFIED,

    /** Event type is unknown or no parser is configured; nothing was recorded. */
    REFUSED_UNKNOWN_EVENT,

    /** Tenant or referenced resource is unknown / belongs to another tenant; nothing was recorded. */
    REFUSED_UNKNOWN_RESOURCE,

    /** Handling failed unexpectedly; changes were rolled back and the event may be retried. */
    FAILED;

    /** Returns {@code true} only when the event's side effects were applied. */
    public boolean isProcessed() {
        return this == PROCESSED;
    }

    /** Returns {@code true} when the request was refused without recording it. */
    public boolean isRefused() {
        return this == REFUSED_UNVERIFIED || this == REFUSED_UNKNOWN_EVENT
                || this == REFUSED_UNKNOWN_RESOURCE;
    }
}

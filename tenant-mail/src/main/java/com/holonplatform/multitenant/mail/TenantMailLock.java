package com.holonplatform.multitenant.mail;

import java.time.Duration;
import java.util.Optional;

/**
 * Guards a tenant's mailbox so that only one node polls it at a time.
 *
 * <p>Without this, a deployment running more than one node has every node polling every tenant on
 * its own schedule. Two nodes that fetch the same unprocessed message before either has recorded it
 * will both classify it, both run the handler and both send a reply — the customer receives the
 * quotation twice. The processed-message store makes the window small, but it does not close it:
 * the gap between fetching a message and recording it is exactly the race.
 *
 * <p>The lock is a <em>lease</em>, not a mutex: it is acquired for a bounded duration and expires
 * on its own. That is deliberate. A node that crashes mid-poll cannot release anything, and a lock
 * that outlives its holder would stop that tenant's mail being processed until an operator
 * intervened. A lease means the worst case is a delay of one lease duration.
 *
 * <p>The corollary is that the lease duration must comfortably exceed the time a single tenant's
 * poll takes. If a poll overruns its lease, another node may legitimately start polling the same
 * mailbox concurrently; implementations should make that visible rather than hide it.
 *
 * <p>Implementations must be thread-safe, and must be backed by state shared across nodes — an
 * in-memory lock provides no protection at all here.
 */
public interface TenantMailLock {

    /**
     * Attempts to acquire the polling lease for a tenant.
     *
     * <p>Never blocks: a tenant already being polled elsewhere is skipped and picked up on a later
     * cycle, which is the right trade for work that is inherently periodic.
     *
     * @param tenantId      the tenant to lock (not null)
     * @param leaseDuration how long the lease is held before expiring on its own (not null,
     *                      positive)
     * @return the held lease, or empty when another node holds it
     */
    Optional<Lease> tryAcquire(String tenantId, Duration leaseDuration);

    /**
     * A held lease, released by {@link #close()}.
     *
     * <p>Implements {@link AutoCloseable} so callers can use try-with-resources and cannot forget
     * to release. {@link #close()} must be idempotent and must never throw: releasing is
     * best-effort cleanup, and a failure to release is recovered by expiry.
     */
    interface Lease extends AutoCloseable {

        /**
         * @return the tenant this lease covers
         */
        String tenantId();

        /**
         * Releases the lease.
         */
        @Override
        void close();
    }

    /**
     * Returns a lock that grants every request.
     *
     * <p>The correct choice for a single-node deployment, where the poller's own re-entrancy guard
     * already prevents overlap, and the only honest choice when no shared store is configured —
     * pretending to lock would be worse than visibly not locking.
     *
     * @return a permissive lock
     */
    static TenantMailLock none() {
        return (tenantId, leaseDuration) -> Optional.of(new Lease() {

            @Override
            public String tenantId() {
                return tenantId;
            }

            @Override
            public void close() {
                // Nothing was acquired.
            }
        });
    }
}

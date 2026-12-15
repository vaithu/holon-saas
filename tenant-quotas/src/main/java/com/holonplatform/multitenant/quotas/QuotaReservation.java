package com.holonplatform.multitenant.quotas;

/**
 * An atomic claim on {@code units} of a quota, held between the check and the write it
 * authorises.
 *
 * <h2>Why a check is not enough</h2>
 * <p>Counting usage and then proceeding is a time-of-check/time-of-use race: with a limit of
 * {@code N} and {@code N-1} rows, every concurrent caller reads {@code N-1}, passes, and writes
 * — overshooting by as many callers as ran in parallel. A reservation closes the gap by
 * recording the in-flight units <em>before</em> the write happens:
 *
 * <pre>{@code
 * QuotaReservation reservation = quotaService.reserve(tenantId, QuotaKeys.MAX_USERS);
 * try {
 *     User created = createUser(...);      // the work being limited
 *     reservation.commit();                // keep the reserved unit
 *     return created;
 * } finally {
 *     reservation.close();                 // releases if commit() never happened
 * }
 * }</pre>
 *
 * <p>Reservations are released automatically by {@link #close()} unless {@link #commit()} has
 * been called, so a failed or abandoned operation gives its units back. Both operations are
 * idempotent.
 *
 * <p><strong>Scope:</strong> the in-flight counter a default implementation keeps is
 * <em>per application instance</em>. Two instances can still each admit one caller at the
 * boundary; make the limit externally consistent (or disable the usage cache) when that matters.
 */
public interface QuotaReservation extends AutoCloseable {

    /** The quota this reservation belongs to. */
    QuotaKey key();

    /** How many units were reserved. */
    long units();

    /** Whether {@link #commit()} has been called. */
    boolean isCommitted();

    /**
     * Keeps the reserved units: the write they authorised succeeded. Idempotent, and a no-op
     * after {@link #release()}.
     */
    void commit();

    /**
     * Returns the reserved units to the pool. Idempotent, and a no-op after {@link #commit()}.
     */
    void release();

    /**
     * Releases the reservation unless it was committed.
     */
    @Override
    default void close() {
        if (!isCommitted()) {
            release();
        }
    }

    /**
     * A reservation that tracks nothing — used by implementations that coordinate in-flight
     * units elsewhere.
     *
     * @param key   the quota key
     * @param units the claimed units
     * @return a no-op reservation
     */
    static QuotaReservation noop(QuotaKey key, long units) {
        return new QuotaReservation() {
            private volatile boolean committed;

            @Override public QuotaKey key()          { return key; }
            @Override public long units()            { return units; }
            @Override public boolean isCommitted()   { return committed; }
            @Override public void commit()           { committed = true; }
            @Override public void release()          { /* nothing tracked */ }
        };
    }
}

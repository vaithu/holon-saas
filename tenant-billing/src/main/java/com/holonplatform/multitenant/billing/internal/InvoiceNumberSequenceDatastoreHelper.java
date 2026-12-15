package com.holonplatform.multitenant.billing.internal;

import com.holonplatform.core.datastore.Datastore;
import com.holonplatform.core.datastore.beans.BeanDatastoreHelper;
import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.multitenant.billing.InvoiceNumberSequence;
import com.holonplatform.multitenant.billing.InvoiceNumberSequenceProperties;
import com.holonplatform.multitenant.config.TenantCoreBeanPropertyFix;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Holon Datastore helper for the gap-free invoice number counter.
 *
 * <p>The counter is advanced with a compare-and-set update guarded on the current value; a
 * caller that loses the race re-reads and retries. No row lock is needed and no number is ever
 * handed out twice.
 */
public class InvoiceNumberSequenceDatastoreHelper {

    private final BeanDatastoreHelper<InvoiceNumberSequence> helper;

    public InvoiceNumberSequenceDatastoreHelper(Datastore datastore) {
        Objects.requireNonNull(datastore, "datastore must not be null");
        TenantCoreBeanPropertyFix.ensureRegistered();
        this.helper = BeanDatastoreHelper.of(datastore, InvoiceNumberSequence.class);
    }

    public Optional<InvoiceNumberSequence> findByKey(String sequenceKey) {
        Objects.requireNonNull(sequenceKey, "sequenceKey must not be null");
        try (Stream<InvoiceNumberSequence> results = helper.findTop(1,
                QueryFilter.eq(InvoiceNumberSequenceProperties.SEQUENCE_KEY, sequenceKey))) {
            return results.findFirst();
        }
    }

    public InvoiceNumberSequence insert(InvoiceNumberSequence sequence) {
        Objects.requireNonNull(sequence, "sequence must not be null");
        return helper.insert(sequence).getResult().orElse(sequence);
    }

    /**
     * Compare-and-set increment of one counter.
     *
     * @param sequenceKey   counter key
     * @param expectedValue value the caller read
     * @param nextValue     value to write ({@code expectedValue + 1})
     * @param updatedAt     update timestamp
     * @return the number of rows updated — {@code 0} when another writer advanced it first
     */
    public long compareAndIncrement(String sequenceKey, long expectedValue, long nextValue, Instant updatedAt) {
        Objects.requireNonNull(sequenceKey, "sequenceKey must not be null");
        Objects.requireNonNull(updatedAt, "updatedAt must not be null");
        return helper.bulkUpdate(
                        QueryFilter.eq(InvoiceNumberSequenceProperties.SEQUENCE_KEY, sequenceKey)
                                .and(QueryFilter.eq(InvoiceNumberSequenceProperties.CURRENT_VALUE,
                                        Long.valueOf(expectedValue))))
                .set(InvoiceNumberSequenceProperties.CURRENT_VALUE, Long.valueOf(nextValue))
                .set(InvoiceNumberSequenceProperties.UPDATED_AT, updatedAt)
                .execute()
                .getAffectedCount();
    }
}

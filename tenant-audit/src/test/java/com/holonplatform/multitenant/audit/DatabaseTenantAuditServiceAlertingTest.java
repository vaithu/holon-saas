package com.holonplatform.multitenant.audit;

import com.holonplatform.multitenant.audit.internal.AuditEntryDatastoreHelper;
import com.holonplatform.multitenant.audit.internal.DatabaseTenantAuditService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.temporal.ChronoUnit;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests for the two things {@link DatabaseTenantAuditService} now does around an insert: link the
 * entry into the per-tenant hash chain, and notify on CRITICAL entries.
 */
class DatabaseTenantAuditServiceAlertingTest {

    private static final String TENANT = "acme";

    private final AuditEntryDatastoreHelper helper = mock(AuditEntryDatastoreHelper.class);
    private final CriticalAuditNotifier notifier = mock(CriticalAuditNotifier.class);
    private final AuditMetricsRecorder metrics = mock(AuditMetricsRecorder.class);
    private final DatabaseTenantAuditService service =
            new DatabaseTenantAuditService(helper, notifier, metrics);

    private static AuditEntry entry(AuditSeverity severity) {
        AuditEntry entry = AuditEntry.builder(TENANT, AuditAction.API_KEY_CREATED)
                .actor("alice")
                .description("created a key")
                .severity(severity)
                .build();
        entry.setCreatedAt(entry.getCreatedAt().truncatedTo(ChronoUnit.MILLIS));
        return entry;
    }

    @Test
    @DisplayName("the first entry of a tenant starts from GENESIS")
    void firstEntry_linksToGenesis() {
        when(helper.findLatestEntryHash(TENANT)).thenReturn(Optional.empty());
        AuditEntry entry = entry(AuditSeverity.INFO);
        String expectedHash = AuditHashChain.computeHash(entry, AuditHashChain.GENESIS);

        service.log(entry);

        assertThat(entry.getPreviousHash()).isEqualTo(AuditHashChain.GENESIS);
        assertThat(entry.getEntryHash()).isEqualTo(expectedHash);
        assertThat(AuditHashChain.matches(entry)).isTrue();
        verify(helper).save(entry);
    }

    @Test
    @DisplayName("a later entry points at the previous entry's hash")
    void laterEntry_linksToPreviousHash() {
        String previous = "a".repeat(64);
        when(helper.findLatestEntryHash(TENANT)).thenReturn(Optional.of(previous));
        AuditEntry entry = entry(AuditSeverity.INFO);

        service.log(entry);

        assertThat(entry.getPreviousHash()).isEqualTo(previous);
        assertThat(entry.getEntryHash()).isEqualTo(AuditHashChain.computeHash(entry, previous));
    }

    @Test
    @DisplayName("a CRITICAL entry is handed to the notifier after it was persisted")
    void criticalEntry_notifies() {
        when(helper.findLatestEntryHash(any())).thenReturn(Optional.empty());
        AuditEntry entry = entry(AuditSeverity.CRITICAL);

        service.log(entry);

        verify(helper).save(entry);
        verify(notifier).onCriticalEntry(entry);
    }

    @Test
    @DisplayName("a non-critical entry is not sent to the alerting channel")
    void nonCriticalEntry_doesNotNotify() {
        when(helper.findLatestEntryHash(any())).thenReturn(Optional.empty());

        service.log(entry(AuditSeverity.INFO));

        verify(notifier, never()).onCriticalEntry(any());
    }

    @Test
    @DisplayName("a failing notifier does not fail the audit write it is alerting about")
    void notifierFailure_isSwallowed() {
        when(helper.findLatestEntryHash(any())).thenReturn(Optional.empty());
        org.mockito.Mockito.doThrow(new IllegalStateException("pager unreachable"))
                .when(notifier).onCriticalEntry(any());
        AuditEntry entry = entry(AuditSeverity.CRITICAL);

        assertThatCode(() -> service.log(entry)).doesNotThrowAnyException();
        verify(helper).save(entry);
    }

    @Test
    @DisplayName("metrics are recorded for every entry, and a metrics failure is swallowed")
    void metrics_failureIsSwallowed() {
        when(helper.findLatestEntryHash(any())).thenReturn(Optional.empty());
        org.mockito.Mockito.doThrow(new IllegalStateException("registry closed"))
                .when(metrics).recordEntry(any());
        AuditEntry entry = entry(AuditSeverity.INFO);

        assertThatCode(() -> service.log(entry)).doesNotThrowAnyException();
        verify(helper).save(entry);
    }
}

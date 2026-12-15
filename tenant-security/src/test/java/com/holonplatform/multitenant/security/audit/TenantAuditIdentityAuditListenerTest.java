package com.holonplatform.multitenant.security.audit;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.audit.AuditAction;
import com.holonplatform.multitenant.audit.AuditEntry;
import com.holonplatform.multitenant.audit.AuditSeverity;
import com.holonplatform.multitenant.audit.TenantAuditService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/**
 * Tests {@link TenantAuditIdentityAuditListener}: the optional bridge from identity-platform
 * events into the existing tenant audit log.
 */
class TenantAuditIdentityAuditListenerTest {

    private TenantAuditService auditService;
    private ObjectProvider<TenantDetailsLoader> loaderProvider;
    private TenantDetailsLoader loader;
    private TenantAuditIdentityAuditListener listener;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        auditService = mock(TenantAuditService.class);
        loader = mock(TenantDetailsLoader.class);
        loaderProvider = mock(ObjectProvider.class);
        when(loaderProvider.getIfAvailable()).thenReturn(loader);
        listener = new TenantAuditIdentityAuditListener(auditService, loaderProvider);
    }

    @AfterEach
    void clearTenantContext() {
        TenantContext.clear();
    }

    private IdentityAuditEvent event(String tenantId, IdentityAuditAction action) {
        return new IdentityAuditEvent(this, tenantId, action, "alice@acme.com",
                "ApiKey", "hsk_abcd1234", "Test event");
    }

    @Test
    void recordsThroughTheAuditServiceWhenTheTenantIsAlreadyBound() {
        TenantContext.set(TenantDetails.builder("acme").build());

        listener.onIdentityAudit(event("acme", IdentityAuditAction.API_KEY_CREATED));

        ArgumentCaptor<AuditEntry> captor = ArgumentCaptor.forClass(AuditEntry.class);
        verify(auditService).log(captor.capture());
        AuditEntry entry = captor.getValue();
        assertThat(entry.getTenantId()).isEqualTo("acme");
        assertThat(entry.getAction()).isEqualTo(AuditAction.API_KEY_CREATED);
        assertThat(entry.getSeverity()).isEqualTo(AuditSeverity.INFO);
        assertThat(entry.getActor()).isEqualTo("alice@acme.com");
        assertThat(entry.getResourceType()).isEqualTo("ApiKey");
        assertThat(entry.getResourceId()).isEqualTo("hsk_abcd1234");
        assertThat(entry.getDescription()).isEqualTo("Test event");
        // The bridge must not need the loader when the tenant is already bound.
        verifyNoInteractions(loader);
    }

    @Test
    void loadsTheTenantAndBindsItAroundTheAuditCall() {
        // A platform-level event (tenant suspension, background job) has no tenant bound; the
        // audit row must still be written into the right tenant schema.
        when(loader.load("acme")).thenReturn(TenantDetails.builder("acme").build());
        List<String> boundTenantDuringCall = new ArrayList<>();
        doAnswer(invocation -> {
            boundTenantDuringCall.add(TenantContext.get().map(TenantDetails::tenantId).orElse(null));
            return null;
        }).when(auditService).log(any(AuditEntry.class));

        listener.onIdentityAudit(event("acme", IdentityAuditAction.SESSION_REVOKED_FOR_TENANT));

        assertThat(boundTenantDuringCall).containsExactly("acme");
        // The previous (empty) context is restored after the call.
        assertThat(TenantContext.get()).isEmpty();
    }

    @Test
    void skipsTheEntryWhenNeitherContextNorLoaderCanResolveTheTenant() {
        when(loader.load("ghost")).thenReturn(null);

        listener.onIdentityAudit(event("ghost", IdentityAuditAction.MFA_ENROLLED));

        verifyNoInteractions(auditService);
    }

    @Test
    void skipsTheEntryWhenNoLoaderBeanExists() {
        TenantAuditIdentityAuditListener withoutLoader = new TenantAuditIdentityAuditListener(
                auditService, mock(ObjectProvider.class));

        // Auditing is best-effort: a missing loader must not break the caller.
        withoutLoader.onIdentityAudit(event("acme", IdentityAuditAction.MFA_ENROLLED));

        verifyNoInteractions(auditService);
    }

    @Test
    void swallowsAuditFailures() {
        TenantContext.set(TenantDetails.builder("acme").build());
        doThrow(new IllegalStateException("audit store down"))
                .when(auditService).log(any(AuditEntry.class));

        // The security operation already succeeded; a broken audit store must not unwind it.
        listener.onIdentityAudit(event("acme", IdentityAuditAction.API_KEY_CREATED));
    }

    @Test
    void ignoresNullEvents() {
        listener.onIdentityAudit(null);
        verifyNoInteractions(auditService);
    }

    @Test
    void mapsActionsAndSeveritiesOntoTheTenantAuditVocabulary() {
        TenantContext.set(TenantDetails.builder("acme").build());
        ArgumentCaptor<AuditEntry> captor = ArgumentCaptor.forClass(AuditEntry.class);

        listener.onIdentityAudit(event("acme", IdentityAuditAction.API_KEY_ROTATED));
        listener.onIdentityAudit(event("acme", IdentityAuditAction.API_KEY_REVOKED));
        listener.onIdentityAudit(event("acme", IdentityAuditAction.SESSION_REVOKED_FOR_USER));
        listener.onIdentityAudit(event("acme", IdentityAuditAction.MFA_CONFIRMED));
        listener.onIdentityAudit(event("acme", IdentityAuditAction.IDENTITY_PROVIDER_CONFIGURED));

        verify(auditService, times(5)).log(captor.capture());
        List<AuditEntry> entries = captor.getAllValues();
        // A rotated key is still a creation event; revocations are WARNING; the rest is INFO.
        assertThat(entries).extracting(AuditEntry::getAction).containsExactly(
                AuditAction.API_KEY_CREATED,
                AuditAction.API_KEY_REVOKED,
                AuditAction.LOGOUT,
                AuditAction.UPDATE,
                AuditAction.SETTINGS_CHANGED);
        assertThat(entries).extracting(AuditEntry::getSeverity).containsExactly(
                AuditSeverity.INFO,
                AuditSeverity.WARNING,
                AuditSeverity.WARNING,
                AuditSeverity.INFO,
                AuditSeverity.INFO);
    }

    @Test
    void fallsBackToTheActionNameWhenNoDescriptionWasSupplied() {
        TenantContext.set(TenantDetails.builder("acme").build());
        IdentityAuditEvent noDescription = new IdentityAuditEvent(this, "acme",
                IdentityAuditAction.MFA_DISABLED, null, null, null, null);
        ArgumentCaptor<AuditEntry> captor = ArgumentCaptor.forClass(AuditEntry.class);

        listener.onIdentityAudit(noDescription);

        verify(auditService).log(captor.capture());
        AuditEntry entry = captor.getValue();
        assertThat(entry.getDescription()).isEqualTo("MFA_DISABLED");
        assertThat(entry.getResourceType()).isEqualTo("Identity");
        assertThat(entry.getActor()).isEqualTo("system");
    }

    @Test
    void doesNotWriteToTheWrongTenantWhenADifferentTenantIsBound() {
        // acme is bound on the thread but the event belongs to umbrella: resolving through the
        // loader is the only way to write the row to the right schema.
        TenantContext.set(TenantDetails.builder("acme").build());
        when(loader.load("umbrella"))
                .thenReturn(TenantDetails.builder("umbrella").build());
        List<Optional<TenantDetails>> boundAtCall = new ArrayList<>();
        doAnswer(invocation -> {
            boundAtCall.add(TenantContext.get());
            return null;
        }).when(auditService).log(any(AuditEntry.class));

        listener.onIdentityAudit(event("umbrella", IdentityAuditAction.API_KEY_CREATED));

        assertThat(boundAtCall).hasSize(1);
        assertThat(boundAtCall.get(0).map(TenantDetails::tenantId)).contains("umbrella");
        // The original binding is restored afterwards.
        assertThat(TenantContext.get().orElseThrow().tenantId()).isEqualTo("acme");
    }
}

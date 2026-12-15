package com.holonplatform.multitenant.whatsapp.service;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.exception.TenantMismatchException;
import com.holonplatform.multitenant.whatsapp.internal.WhatsAppConversationDatastoreHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ConversationWindowTrackerTest {

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("scheduled purge binds each tenant and never runs in the platform schema")
    void evictExpiredWindows_bindsEachTenant() {
        WhatsAppConversationDatastoreHelper helper = mock(WhatsAppConversationDatastoreHelper.class);
        List<TenantDetails> tenants = List.of(
                TenantDetails.builder("tenant-a").build(),
                TenantDetails.builder("tenant-b").build());
        AtomicBoolean sourceInPlatformScope = new AtomicBoolean(false);
        List<String> deletedFor = new ArrayList<>();

        when(helper.deleteExpiredWindows(any(Instant.class))).thenAnswer(inv -> {
            deletedFor.add(TenantContext.peekTenantId());
            return 1L;
        });

        ConversationWindowTracker tracker = new ConversationWindowTracker(helper, () -> {
            sourceInPlatformScope.set(TenantContext.isPlatformScope());
            return tenants;
        });

        tracker.evictExpiredWindows();

        assertThat(sourceInPlatformScope.get()).isTrue();
        assertThat(deletedFor).containsExactly("tenant-a", "tenant-b");
        assertThat(TenantContext.peekTenantId()).isNull();
        assertThat(TenantContext.isPlatformScope()).isFalse();
    }

    @Test
    @DisplayName("scheduled purge is a no-op without a tenant directory (never touches platform schema)")
    void evictExpiredWindows_withoutTenantSource_doesNothing() {
        WhatsAppConversationDatastoreHelper helper = mock(WhatsAppConversationDatastoreHelper.class);
        ConversationWindowTracker tracker = new ConversationWindowTracker(helper);

        tracker.evictExpiredWindows();

        verify(helper, never()).deleteExpiredWindows(any(Instant.class));
    }

    @Test
    @DisplayName("tracker rejects cross-tenant access")
    void tenantMethods_rejectMismatch() {
        WhatsAppConversationDatastoreHelper helper = mock(WhatsAppConversationDatastoreHelper.class);
        ConversationWindowTracker tracker = new ConversationWindowTracker(helper);
        TenantContext.set(TenantDetails.builder("tenant-a").build());

        assertThatThrownBy(() -> tracker.hasOpenFreeWindow("tenant-b", "+15551234567"))
                .isInstanceOf(TenantMismatchException.class);
    }
}

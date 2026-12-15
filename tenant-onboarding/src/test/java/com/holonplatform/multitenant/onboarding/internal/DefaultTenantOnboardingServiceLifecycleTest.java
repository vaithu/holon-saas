package com.holonplatform.multitenant.onboarding.internal;

import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.data.migration.TenantSchemaInitializer;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleEvent;
import com.holonplatform.multitenant.onboarding.ProvisioningHistoryEntry;
import com.holonplatform.multitenant.onboarding.TenantOnboardingRequest;
import com.holonplatform.multitenant.onboarding.TenantOnboardingService;
import com.holonplatform.multitenant.onboarding.exception.TenantOnboardingException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

/**
 * Tests the lifecycle hooks added to {@link DefaultTenantOnboardingService}: provisioning history
 * (whose whole point is to survive a failed provisioning attempt) and the lease-aware stale
 * cleanup the scheduled reaper drives.
 */
@ExtendWith(MockitoExtension.class)
class DefaultTenantOnboardingServiceLifecycleTest {

	@Mock TenantSchemaInitializer schemaInitializer;
	@Mock ApplicationEventPublisher eventPublisher;

	private FakeTenantRepository repository;
	private DefaultTenantOnboardingService service;

	@BeforeEach
	void setUp() {
		repository = new FakeTenantRepository();
		service = new DefaultTenantOnboardingService(repository, schemaInitializer, eventPublisher);
	}

	@Test
	void onboard_recordsProvisioningHistory() {
		service.onboard(TenantOnboardingRequest.builder("acme").plan(TenantPlan.FREE).build());

		assertThat(service.provisioningHistory("acme"))
				.extracting(ProvisioningHistoryEntry::event)
				.containsExactly(ProvisioningHistoryEntry.PROVISIONING_STARTED,
						ProvisioningHistoryEntry.PROVISIONING_ACTIVATED);
	}

	@Test
	void failedResume_keepsRowAndRecordsResumeHistory() {
		repository.save(provisioningTenant("stuck", System.currentTimeMillis()));
		doThrow(new RuntimeException("schema migration exploded")).when(schemaInitializer).migrate("stuck");

		assertThatExceptionOfType(TenantOnboardingException.class)
				.isThrownBy(() -> service.resumeProvisioning("stuck"));

		// A resume failure must not roll the existing row back: the reaper retries it, and the
		// history is how an operator sees how many times recovery was attempted.
		TenantDetails stillThere = repository.findById("stuck").orElseThrow();
		assertThat(stillThere.status()).isEqualTo(TenantStatus.PROVISIONING);
		assertThat(service.provisioningHistory("stuck"))
				.extracting(ProvisioningHistoryEntry::event)
				.containsExactly(ProvisioningHistoryEntry.RESUME_STARTED, ProvisioningHistoryEntry.RESUME_FAILED);
		assertThat(service.provisioningHistory("stuck").getLast().detail())
				.contains("schema migration exploded");
	}

	@Test
	void cleanupStaleProvisioning_stopsWhenJobLockLeaseIsLost() {
		DeletingFakeTenantRepository deleting = new DeletingFakeTenantRepository();
		DefaultTenantOnboardingService svc =
				new DefaultTenantOnboardingService(deleting, schemaInitializer, eventPublisher);
		long stale = System.currentTimeMillis() - Duration.ofHours(2).toMillis();
		deleting.save(provisioningTenant("stale-a", stale));
		deleting.save(provisioningTenant("stale-b", stale));

		AtomicInteger leaseChecks = new AtomicInteger();
		// Held for the first tenant, lost before the second.
		BooleanSupplier lease = () -> leaseChecks.getAndIncrement() == 0;

		int removed = svc.cleanupStaleProvisioning(Duration.ofMinutes(30), lease);

		assertThat(removed).isEqualTo(1);
		assertThat(deleting.store).hasSize(1);
	}

	@Test
	void cleanupStaleProvisioning_whenRepositoryCannotDelete_marksDeletedAndRecordsHistory() {
		// FakeTenantRepository deliberately does not implement deleteById, so this exercises the
		// fallback for repositories that predate the operation.
		DefaultTenantOnboardingService svc =
				new DefaultTenantOnboardingService(repository, schemaInitializer, eventPublisher);
		repository.save(provisioningTenant("stale", System.currentTimeMillis() - Duration.ofHours(2).toMillis()));

		int removed = svc.cleanupStaleProvisioning(Duration.ofMinutes(30));

		assertThat(removed).isEqualTo(1);
		TenantDetails cleaned = repository.findById("stale").orElseThrow();
		assertThat(cleaned.status()).isEqualTo(TenantStatus.DELETED);
		assertThat(repository.store).containsKey("stale");
		assertThat(service.provisioningHistory("stale"))
				.extracting(ProvisioningHistoryEntry::event)
				.contains(ProvisioningHistoryEntry.STALE_CLEANED);
	}

	@Test
	void cleanupStaleProvisioning_publishesLifecycleEvent() {
		DeletingFakeTenantRepository deleting = new DeletingFakeTenantRepository();
		DefaultTenantOnboardingService svc =
				new DefaultTenantOnboardingService(deleting, schemaInitializer, eventPublisher);
		deleting.save(provisioningTenant("stale", System.currentTimeMillis() - Duration.ofHours(2).toMillis()));

		svc.cleanupStaleProvisioning(Duration.ofMinutes(30));

		ArgumentCaptor<ApplicationEvent> captor = ArgumentCaptor.forClass(ApplicationEvent.class);
		verify(eventPublisher, atLeastOnce()).publishEvent(captor.capture());
		List<TenantLifecycleEvent> lifecycleEvents = captor.getAllValues().stream()
				.filter(TenantLifecycleEvent.class::isInstance)
				.map(TenantLifecycleEvent.class::cast)
				.toList();
		assertThat(lifecycleEvents)
				.extracting(TenantLifecycleEvent::getPhase)
				.contains(TenantLifecycleEvent.Phase.PROVISIONING_STALE_RECOVERED);
	}

	@Test
	void provisioningHistory_unknownTenant_isEmpty() {
		assertThat(service.provisioningHistory("nope")).isEmpty();
	}

	private static TenantDetails provisioningTenant(String tenantId, long startedAtMillis) {
		return TenantDetails.builder(tenantId).plan(TenantPlan.FREE)
				.status(TenantStatus.PROVISIONING)
				.attribute(TenantOnboardingService.PROVISIONING_STARTED_AT_ATTRIBUTE,
						Long.toString(startedAtMillis))
				.build();
	}
}

package com.holonplatform.multitenant.onboarding.config;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The configuration rules {@link OnboardingReaperProperties} enforces at startup, on top of what its
 * setters already reject: an abandonment window shorter than the staleness window would drop the
 * schema of tenants the reaper never tried to resume.
 */
class OnboardingReaperPropertiesValidationTest {

	@Test
	void theShippedDefaultsAreValid() {
		assertThatCode(() -> new OnboardingReaperProperties().validate()).doesNotThrowAnyException();
	}

	@Test
	void anEnabledReaperNeedsAUsableInterval() {
		OnboardingReaperProperties properties = new OnboardingReaperProperties();
		properties.setFixedDelayMs(0L);

		assertThatThrownBy(properties::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.onboarding.reaper.fixed-delay-ms");
	}

	@Test
	void abandoningBeforeResumingIsRejected() {
		OnboardingReaperProperties properties = new OnboardingReaperProperties();
		properties.setStaleAfter(Duration.ofHours(24));
		properties.setAbandonAfter(Duration.ofMinutes(30));

		assertThatThrownBy(properties::validate)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("holon.tenant.onboarding.reaper.abandon-after")
				.hasMessageContaining("must not be shorter than");
	}

	@Test
	void equalAgesAreAccepted() {
		OnboardingReaperProperties properties = new OnboardingReaperProperties();
		properties.setStaleAfter(Duration.ofHours(1));
		properties.setAbandonAfter(Duration.ofHours(1));

		assertThatCode(properties::validate).doesNotThrowAnyException();
	}

	@Test
	void aDisabledReaperIsNotChecked() {
		OnboardingReaperProperties properties = new OnboardingReaperProperties();
		properties.setEnabled(false);
		properties.setFixedDelayMs(0L);
		properties.setStaleAfter(Duration.ofHours(24));
		properties.setAbandonAfter(Duration.ofMinutes(30));

		assertThatCode(properties::validate).doesNotThrowAnyException();
	}
}
package com.holonplatform.multitenant.security.mfa;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.security.testing.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link DefaultMfaStepUpService}.
 */
class DefaultMfaStepUpServiceTest {

    private static final String TENANT = "acme";
    private static final String USER = "jane@acme.com";
    private static final String PURPOSE = "billing.export";

    private MutableClock clock;
    private DefaultTenantMfaService mfaService;
    private DefaultMfaStepUpService stepUpService;
    private String secret;

    @BeforeEach
    void setUp() {
        // MFA enrolment is tenant-scoped and refuses a caller-supplied tenant id when nothing is
        // bound, so the default state is the tenant the test enrols in.
        TenantContext.set(TenantDetails.builder(TENANT).build());
        clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        InMemoryTenantMfaStore store = new InMemoryTenantMfaStore();
        mfaService = new DefaultTenantMfaService(store, clock, null,
                "Acme", 6, 30, 1, 5);
        MfaEnrollmentResult enrollment = mfaService.enroll(TENANT, USER, USER);
        secret = enrollment.secret();
        mfaService.confirmEnrollment(TENANT, USER, Totp.generateCode(secret, clock.instant()));
        stepUpService = new DefaultMfaStepUpService(mfaService, clock, Duration.ofMinutes(5));
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void requiresStepUpUntilVerified() {
        assertThat(stepUpService.isStepUpValid(TENANT, USER, PURPOSE)).isFalse();
        assertThatThrownBy(() -> stepUpService.requireStepUp(TENANT, USER, PURPOSE))
                .isInstanceOf(MfaStepUpRequiredException.class)
                .hasFieldOrPropertyWithValue("purpose", PURPOSE);

        String wrong = Totp.generateCode(secret, clock.instant()).equals("000000")
                ? "111111" : "000000";
        assertThat(stepUpService.completeStepUp(TENANT, USER, PURPOSE, wrong)).isFalse();
        assertThat(stepUpService.isStepUpValid(TENANT, USER, PURPOSE)).isFalse();

        String code = Totp.generateCode(secret, clock.instant());
        assertThat(stepUpService.completeStepUp(TENANT, USER, PURPOSE, code)).isTrue();
        assertThat(stepUpService.isStepUpValid(TENANT, USER, PURPOSE)).isTrue();
        stepUpService.requireStepUp(TENANT, USER, PURPOSE);
    }

    @Test
    void grantExpiresAfterValidityAndIsScopedByPurpose() {
        stepUpService.completeStepUp(TENANT, USER, PURPOSE,
                Totp.generateCode(secret, clock.instant()));
        assertThat(stepUpService.isStepUpValid(TENANT, USER, "other.purpose")).isFalse();

        clock.advance(Duration.ofMinutes(4));
        assertThat(stepUpService.isStepUpValid(TENANT, USER, PURPOSE)).isTrue();

        clock.advance(Duration.ofMinutes(2));
        assertThat(stepUpService.isStepUpValid(TENANT, USER, PURPOSE)).isFalse();
        assertThatThrownBy(() -> stepUpService.requireStepUp(TENANT, USER, PURPOSE))
                .isInstanceOf(MfaStepUpRequiredException.class);
    }

    @Test
    void clearStepUpAndClearForUserRevokeGrants() {
        String code = Totp.generateCode(secret, clock.instant());
        stepUpService.completeStepUp(TENANT, USER, PURPOSE, code);
        stepUpService.clearStepUp(TENANT, USER, PURPOSE);
        assertThat(stepUpService.isStepUpValid(TENANT, USER, PURPOSE)).isFalse();

        stepUpService.completeStepUp(TENANT, USER, PURPOSE, code);
        stepUpService.completeStepUp(TENANT, USER, "other.purpose", code);
        stepUpService.clearForUser(TENANT, USER);
        assertThat(stepUpService.isStepUpValid(TENANT, USER, PURPOSE)).isFalse();
        assertThat(stepUpService.isStepUpValid(TENANT, USER, "other.purpose")).isFalse();
    }

    @Test
    void backupCodeCanCompleteStepUp() {
        MfaEnrollmentResult enrollment = mfaService.enroll(TENANT, USER, USER);
        // Re-enrolling resets the credential to unconfirmed; confirm it with the new secret.
        String newSecret = enrollment.secret();
        mfaService.confirmEnrollment(TENANT, USER, Totp.generateCode(newSecret, clock.instant()));
        String backupCode = enrollment.backupCodes().get(0);

        assertThat(stepUpService.completeStepUp(TENANT, USER, "approve", backupCode)).isTrue();
        assertThat(stepUpService.isStepUpValid(TENANT, USER, "approve")).isTrue();
    }
}

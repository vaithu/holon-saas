package com.holonplatform.multitenant.security.mfa;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.exception.TenantMismatchException;
import com.holonplatform.multitenant.security.audit.IdentityAuditAction;
import com.holonplatform.multitenant.security.audit.IdentityAuditEvent;
import com.holonplatform.multitenant.security.testing.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests {@link DefaultTenantMfaService}.
 */
class DefaultTenantMfaServiceTest {

    private static final String TENANT = "acme";
    private static final String USER = "jane@acme.com";

    private MutableClock clock;
    private InMemoryTenantMfaStore store;
    private List<IdentityAuditEvent> auditEvents;
    private DefaultTenantMfaService service;

    @BeforeEach
    void setUp() {
        // MFA enrolment is tenant-scoped and refuses a caller-supplied tenant id when nothing is
        // bound, so the default state is the tenant the test enrols in.
        TenantContext.set(TenantDetails.builder(TENANT).build());
        clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        store = new InMemoryTenantMfaStore();
        auditEvents = new ArrayList<>();
        service = new DefaultTenantMfaService(store, clock, auditEvents::add,
                "Acme", 6, 30, 1, 5);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private String currentCode(String secret) {
        return Totp.generateCode(secret, clock.instant());
    }

    /** A syntactically valid 6-digit code that is guaranteed not to be the current code. */
    private String wrongCode(String secret) {
        return currentCode(secret).equals("000000") ? "111111" : "000000";
    }

    @Test
    void enrollCreatesPendingEnrolmentWithBackupCodeHashesOnly() {
        MfaEnrollmentResult result = service.enroll(TENANT, USER, USER);

        assertThat(result.secret()).isNotBlank();
        assertThat(result.otpauthUri()).startsWith("otpauth://totp/")
                .contains("secret=" + result.secret())
                .contains("issuer=Acme");
        assertThat(result.backupCodes()).hasSize(5);
        assertThat(new HashSet<>(result.backupCodes())).hasSize(5);

        MfaCredential stored = store.find(TENANT, USER).orElseThrow();
        assertThat(stored.secret()).isEqualTo(result.secret());
        assertThat(stored.confirmed()).isFalse();
        assertThat(stored.isActive()).isFalse();
        assertThat(service.isMfaEnabled(TENANT, USER)).isFalse();

        assertThat(store.unusedBackupCodeCount(TENANT, USER)).isEqualTo(5);
        // The store holds hashes; a plaintext code must not equal its stored hash.
        String plaintext = result.backupCodes().get(0);
        assertThat(DefaultTenantMfaService.hashBackupCode(plaintext)).isNotEqualTo(plaintext);
    }

    @Test
    void confirmRequiresValidCodeAndActivatesMfa() {
        MfaEnrollmentResult result = service.enroll(TENANT, USER, USER);

        assertThat(service.confirmEnrollment(TENANT, USER, wrongCode(result.secret()))).isFalse();
        assertThat(service.isMfaEnabled(TENANT, USER)).isFalse();

        assertThat(service.confirmEnrollment(TENANT, USER, currentCode(result.secret()))).isTrue();
        assertThat(service.isMfaEnabled(TENANT, USER)).isTrue();
        assertThat(store.find(TENANT, USER).orElseThrow().confirmedAt()).isEqualTo(clock.instant());
        assertThat(auditEvents)
                .extracting(IdentityAuditEvent::getAction)
                .contains(IdentityAuditAction.MFA_CONFIRMED);
    }

    @Test
    void verifyCodeChecksActiveEnrolmentAndTimeWindow() {
        MfaEnrollmentResult result = service.enroll(TENANT, USER, USER);
        String code = currentCode(result.secret());

        // Not confirmed yet: verification must fail closed.
        assertThat(service.verifyCode(TENANT, USER, code)).isFalse();

        service.confirmEnrollment(TENANT, USER, code);
        assertThat(service.verifyCode(TENANT, USER, currentCode(result.secret()))).isTrue();
        assertThat(service.verifyCode(TENANT, USER, wrongCode(result.secret()))).isFalse();

        // Code from two steps ago is outside the allowed drift (1 step each way).
        clock.advance(Duration.ofSeconds(90));
        assertThat(service.verifyCode(TENANT, USER, code)).isFalse();
    }

    @Test
    void backupCodeIsConsumedExactlyOnce() {
        MfaEnrollmentResult result = service.enroll(TENANT, USER, USER);
        service.confirmEnrollment(TENANT, USER, currentCode(result.secret()));
        String code = result.backupCodes().get(0);

        assertThat(service.verifyBackupCode(TENANT, USER, code)).isTrue();
        assertThat(service.verifyBackupCode(TENANT, USER, code)).isFalse();
        assertThat(store.unusedBackupCodeCount(TENANT, USER)).isEqualTo(4);
        // Dashes/case are normalised, so the same consumed code still fails in another format.
        assertThat(service.verifyBackupCode(TENANT, USER, code.replace("-", "").toLowerCase())).isFalse();
    }

    @Test
    void disableRemovesEnrolmentAndBackupCodes() {
        MfaEnrollmentResult result = service.enroll(TENANT, USER, USER);
        service.confirmEnrollment(TENANT, USER, currentCode(result.secret()));

        assertThat(service.disable(TENANT, USER)).isTrue();
        assertThat(service.disable(TENANT, USER)).isFalse();
        assertThat(service.isMfaEnabled(TENANT, USER)).isFalse();
        assertThat(store.find(TENANT, USER)).isEmpty();
        assertThat(store.unusedBackupCodeCount(TENANT, USER)).isZero();
        assertThat(auditEvents)
                .extracting(IdentityAuditEvent::getAction)
                .contains(IdentityAuditAction.MFA_DISABLED);
    }

    @Test
    void requirementDefaultsToDisabledAndCanBeChanged() {
        assertThat(service.getRequirement(TENANT)).isEqualTo(MfaRequirement.DISABLED);
        assertThat(service.isMfaRequired(TENANT)).isFalse();

        service.setRequirement(TENANT, MfaRequirement.REQUIRED);
        assertThat(service.getRequirement(TENANT)).isEqualTo(MfaRequirement.REQUIRED);
        assertThat(service.isMfaRequired(TENANT)).isTrue();

        service.setRequirement(TENANT, MfaRequirement.OPTIONAL);
        assertThat(service.isMfaRequired(TENANT)).isFalse();
        assertThat(auditEvents)
                .extracting(IdentityAuditEvent::getAction)
                .contains(IdentityAuditAction.MFA_REQUIREMENT_CHANGED);
    }

    @Test
    void rejectsCrossTenantAddressing() {
        TenantContext.set(TenantDetails.builder("other").build());
        assertThatThrownBy(() -> service.enroll(TENANT, USER, USER))
                .isInstanceOf(TenantMismatchException.class);
        assertThatThrownBy(() -> service.setRequirement(TENANT, MfaRequirement.REQUIRED))
                .isInstanceOf(TenantMismatchException.class);
    }
}

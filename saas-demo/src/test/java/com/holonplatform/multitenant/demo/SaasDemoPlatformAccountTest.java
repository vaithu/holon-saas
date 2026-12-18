package com.holonplatform.multitenant.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.demo.account.PlatformAccountStore;
import com.holonplatform.multitenant.demo.config.PlatformAdmin;
import com.holonplatform.multitenant.demo.service.DemoTenantProvisioner;
import com.holonplatform.multitenant.signup.password.PasswordResetService;

/**
 * The platform account table is the single place where sign-up, login and password reset agree
 * on a password, and it is the reference application's implementation of the framework's
 * {@code AccountCredentialsStore}.
 *
 * <p>These tests exercise the store through the flows that actually call it — sign-up, password
 * change and token-based reset — rather than asserting on repository calls, because the flows run
 * one side of the work in the tenant schema (the reset token) and the other in the platform schema
 * (the credential). A store that routed either write to the wrong schema, or that forgot to
 * implement {@code findEncodedPassword}/{@code updatePassword}, would fail closed here.
 */
@SpringBootTest
class SaasDemoPlatformAccountTest {

    @Autowired private DemoTenantProvisioner               provisioner;
    @Autowired private PlatformAccountStore                accountStore;
    @Autowired private PasswordEncoder                     passwordEncoder;
    @Autowired private ObjectProvider<PasswordResetService> passwordResetService;

    private TenantDetails workspace;
    private String        ownerEmail;

    @BeforeEach
    void signUpAWorkspace() {
        long stamp = System.nanoTime() % 100000;
        ownerEmail = "owner@pw-" + stamp + ".test";
        workspace  = provisioner.signUpWorkspace("pw-" + stamp, "Acme Ltd", ownerEmail, "owner-secret");
    }

    @Test
    void signUpStoresTheOwnersHashWhereTheLoginPathReadsIt() {
        String hash = accountStore.findEncodedPassword(workspace.tenantId(), ownerEmail).orElseThrow();

        assertThat(passwordEncoder.matches("owner-secret", hash)).isTrue();
        // The pre-existing public accessor must answer identically, so DemoUserDetailsService
        // keeps authenticating against the same row.
        assertThat(accountStore.findPasswordHash(workspace.tenantId(), ownerEmail)).contains(hash);
    }

    @Test
    void changingAPasswordReplacesTheStoredHashAndTheOldPasswordStopsWorking() {
        TenantContextTemplate.run(workspace, () -> passwordResetService.getObject()
                .changePassword(workspace.tenantId(), ownerEmail, "owner-secret", "brand-new-secret-1"));

        String hash = accountStore.findEncodedPassword(workspace.tenantId(), ownerEmail).orElseThrow();
        assertThat(passwordEncoder.matches("brand-new-secret-1", hash)).isTrue();
        assertThat(passwordEncoder.matches("owner-secret", hash)).isFalse();
    }

    @Test
    void aResetTokenLetsTheOwnerSetANewPassword() {
        String token = TenantContextTemplate.call(workspace,
                () -> passwordResetService.getObject().requestReset(workspace.tenantId(), ownerEmail));

        TenantContextTemplate.run(workspace, () -> passwordResetService.getObject()
                .confirmReset(workspace.tenantId(), token, "reset-secret-9"));

        String hash = accountStore.findEncodedPassword(workspace.tenantId(), ownerEmail).orElseThrow();
        assertThat(passwordEncoder.matches("reset-secret-9", hash)).isTrue();
    }

    @Test
    void updatingAPasswordForAnUnknownAccountFailsClosed() {
        assertThat(accountStore.findEncodedPassword(workspace.tenantId(), "nobody@nowhere.test")).isEmpty();

        // A reset that matched no row must not look like it succeeded: the caller would otherwise
        // report a completed reset while the old password still opens the account.
        assertThatThrownBy(() -> accountStore.updatePassword(
                workspace.tenantId(), "nobody@nowhere.test", "hash"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void creatingAnExistingAccountIsRefusedRatherThanOverwritingIt() {
        assertThat(accountStore.create(workspace.tenantId(), ownerEmail,
                passwordEncoder.encode("hijack-secret-1"))).isFalse();

        String hash = accountStore.findEncodedPassword(workspace.tenantId(), ownerEmail).orElseThrow();
        assertThat(passwordEncoder.matches("owner-secret", hash)).isTrue();
    }

    @Test
    void theOperatorAccountIsReadableWithNoTenantBound() {
        // The operator row is the reason the platform schema is reachable at all from a thread
        // that has no tenant: the store must not require a bound tenant to find it.
        Optional<String> hash = accountStore.findEncodedPassword(PlatformAdmin.WORKSPACE, PlatformAdmin.EMAIL);

        assertThat(hash).isPresent();
        assertThat(passwordEncoder.matches(PlatformAdmin.PASSWORD, hash.orElseThrow())).isTrue();
    }
}

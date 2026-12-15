package com.holonplatform.multitenant.signup.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.onboarding.TenantOnboardingService;
import com.holonplatform.multitenant.onboarding.TenantRepository;
import com.holonplatform.multitenant.signup.AccountCredentialsStore;
import com.holonplatform.multitenant.signup.SignupException;
import com.holonplatform.multitenant.signup.SignupRequest;
import com.holonplatform.multitenant.signup.password.PasswordPolicy;
import com.holonplatform.multitenant.users.TenantUserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Guards the exact (byte-identical) password validation messages asserted by the existing
 * sign-up tests after validation was delegated to {@link PasswordPolicy}.
 */
class DefaultSignupServicePasswordPolicyTest {

    private TenantOnboardingService onboardingService;
    private TenantRepository tenantRepository;
    private TenantUserService tenantUserService;
    private AccountCredentialsStore credentialsStore;
    private PasswordEncoder passwordEncoder;
    private DefaultSignupService service;

    @BeforeEach
    void setUp() {
        onboardingService = mock(TenantOnboardingService.class);
        tenantRepository = mock(TenantRepository.class);
        tenantUserService = mock(TenantUserService.class);
        credentialsStore = mock(AccountCredentialsStore.class);
        passwordEncoder = mock(PasswordEncoder.class);
        service = new DefaultSignupService(onboardingService, tenantRepository, tenantUserService,
                credentialsStore, passwordEncoder);
    }

    @AfterEach
    void clear() {
        TenantContext.clear();
    }

    private static SignupRequest request(String password) {
        return SignupRequest.builder("acme", "owner@acme.test", password).build();
    }

    @Test
    void tooShort_passwordMessageIsUnchanged() {
        assertThatThrownBy(() -> service.signup(request("abc12!")))
                .isInstanceOf(SignupException.class)
                .hasMessage(PasswordPolicy.MESSAGE_TOO_SHORT);
        verifyNoInteractions(onboardingService, credentialsStore);
    }

    @Test
    void tooLong_passwordMessageIsUnchanged() {
        String tooLong = "a1" + "x".repeat(PasswordPolicy.MAX_LENGTH);
        assertThatThrownBy(() -> service.signup(request(tooLong)))
                .isInstanceOf(SignupException.class)
                .hasMessage(PasswordPolicy.MESSAGE_TOO_LONG);
        verifyNoInteractions(onboardingService, credentialsStore);
    }

    @Test
    void missingDigitOrSymbol_passwordMessageIsUnchanged() {
        assertThatThrownBy(() -> service.signup(request("onlyletters")))
                .isInstanceOf(SignupException.class)
                .hasMessage(PasswordPolicy.MESSAGE_COMPOSITION);
        verifyNoInteractions(onboardingService, credentialsStore);
    }
}

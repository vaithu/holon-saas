package com.holonplatform.multitenant.signup.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantIdentifiers;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.onboarding.TenantOnboardingResult;
import com.holonplatform.multitenant.onboarding.TenantOnboardingService;
import com.holonplatform.multitenant.onboarding.TenantRepository;
import com.holonplatform.multitenant.onboarding.exception.TenantAlreadyExistsException;
import com.holonplatform.multitenant.signup.AccountCredentialsStore;
import com.holonplatform.multitenant.signup.SignupException;
import com.holonplatform.multitenant.signup.SignupRequest;
import com.holonplatform.multitenant.users.TenantRole;
import com.holonplatform.multitenant.users.TenantUser;
import com.holonplatform.multitenant.users.TenantUserException;
import com.holonplatform.multitenant.users.TenantUserService;
import com.holonplatform.multitenant.users.TenantUserStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@code DefaultSignupService}'s validation, ownership-gated resume,
 * race-safe credential creation, exception narrowing, and slug generation.
 */
class DefaultSignupServiceValidationTest {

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
		when(passwordEncoder.encode(anyString())).thenReturn("encoded");
		service = new DefaultSignupService(onboardingService, tenantRepository, tenantUserService,
				credentialsStore, passwordEncoder);
	}

	@AfterEach
	void clear() {
		TenantContext.clear();
	}

	private static SignupRequest request(String tenantId, String email, String password) {
		return SignupRequest.builder(tenantId, email, password).build();
	}

	private void stubFreshOnboarding(String tenantId) {
		TenantDetails active = TenantDetails.builder(tenantId)
				.plan(TenantPlan.FREE).status(TenantStatus.ACTIVE).build();
		when(onboardingService.onboard(any())).thenReturn(TenantOnboardingResult.success(active));
	}

	// ── Input validation ──────────────────────────────────────────────────────

	@Test
	void signup_rejectsInvalidTenantIdentifier() {
		assertThatThrownBy(() -> service.signup(request("-bad-id", "owner@acme.test", "s3cr3t!9")))
				.isInstanceOf(SignupException.class);
		assertThatThrownBy(() -> service.signup(request("ab", "owner@acme.test", "s3cr3t!9")))
				.isInstanceOf(SignupException.class);
		verifyNoInteractions(onboardingService, credentialsStore);
	}

	@Test
	void signup_rejectsInvalidEmailFormat() {
		assertThatThrownBy(() -> service.signup(request("acme", "not-an-email", "s3cr3t!9")))
				.isInstanceOf(SignupException.class)
				.hasMessageContaining("email");
		verifyNoInteractions(onboardingService, credentialsStore);
	}

	@Test
	void signup_rejectsShortPassword() {
		assertThatThrownBy(() -> service.signup(request("acme", "owner@acme.test", "abc12!")))
				.isInstanceOf(SignupException.class)
				.hasMessageContaining("at least");
		verifyNoInteractions(onboardingService, credentialsStore);
	}

	@Test
	void signup_rejectsPasswordWithoutDigitOrSymbol() {
		assertThatThrownBy(() -> service.signup(request("acme", "owner@acme.test", "onlyletters")))
				.isInstanceOf(SignupException.class)
				.hasMessageContaining("digit or symbol");
		verifyNoInteractions(onboardingService, credentialsStore);
	}

	// ── Duplicate email / race safety ─────────────────────────────────────────

	@Test
	void signup_rejectsDuplicateEmail() {
		when(credentialsStore.existsByEmail("acme", "owner@acme.test")).thenReturn(true);

		assertThatThrownBy(() -> service.signup(request("acme", "owner@acme.test", "s3cr3t!9")))
				.isInstanceOf(SignupException.class)
				.hasMessageContaining("already exists");
		verifyNoInteractions(onboardingService);
	}

	@Test
	void signup_whenCredentialCreateLosesRace_failsAndUsesPlatformScope() {
		stubFreshOnboarding("acme");
		when(credentialsStore.existsByEmail("acme", "owner@acme.test")).thenReturn(false);
		AtomicBoolean platformScope = new AtomicBoolean(false);
		when(credentialsStore.create("acme", "owner@acme.test", "encoded")).thenAnswer(inv -> {
			platformScope.set(TenantContext.isPlatformScope());
			return false;
		});

		assertThatThrownBy(() -> service.signup(request("acme", "owner@acme.test", "s3cr3t!9")))
				.isInstanceOf(SignupException.class)
				.hasMessageContaining("already exists");
		assertThat(platformScope.get()).isTrue();
	}

	@Test
	void signup_translatesCredentialUniqueConstraintViolationToSignupException() {
		stubFreshOnboarding("acme");
		when(credentialsStore.existsByEmail("acme", "owner@acme.test")).thenReturn(false);
		when(credentialsStore.create("acme", "owner@acme.test", "encoded"))
				.thenThrow(new RuntimeException("insert failed",
						new SQLException("duplicate key", "23505")));

		assertThatThrownBy(() -> service.signup(request("acme", "owner@acme.test", "s3cr3t!9")))
				.isInstanceOf(SignupException.class)
				.hasMessageContaining("already exists");
	}

	// ── Narrowed TenantUserException handling ─────────────────────────────────

	@Test
	void signup_doesNotSwallowNonMembershipPersistenceFailure() {
		stubFreshOnboarding("acme");
		when(credentialsStore.existsByEmail("acme", "owner@acme.test")).thenReturn(false);
		when(tenantUserService.acceptInvitation(anyString(), anyString(), anyString(),
				eq(TenantRole.OWNER), isNull()))
				.thenThrow(new TenantUserException("database connection lost", "acme", "u1"));

		assertThatThrownBy(() -> service.signup(request("acme", "owner@acme.test", "s3cr3t!9")))
				.isInstanceOf(TenantUserException.class)
				.hasMessageContaining("database connection lost");
		verify(credentialsStore, never()).create(anyString(), anyString(), anyString());
	}

	// ── Ownership-gated resume ────────────────────────────────────────────────

	@Test
	void signup_refusesResume_whenExistingWorkspaceHasActiveOwner() {
		assertExistingWorkspaceResume(TenantUserStatus.ACTIVE, false);
	}

	@Test
	void signup_refusesResume_whenExistingWorkspaceHasSuspendedOwner() {
		// A suspended owner still owns the workspace: resuming it would hand OWNER to whoever signs
		// up, without any proof of ownership. Only a workspace with no owner at all is resumable.
		assertExistingWorkspaceResume(TenantUserStatus.SUSPENDED, false);
	}

	@Test
	void signup_resumes_whenExistingWorkspaceHasNoOwnerAtAll() {
		assertExistingWorkspaceResume(null, true);
	}

	private void assertExistingWorkspaceResume(TenantUserStatus ownerStatus, boolean shouldResume) {
		String tenantId = "existing";
		String email = "owner@existing.test";
		TenantDetails active = TenantDetails.builder(tenantId)
				.plan(TenantPlan.FREE).status(TenantStatus.ACTIVE).build();

		when(onboardingService.onboard(any())).thenThrow(new TenantAlreadyExistsException(tenantId));
		when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(active));
		if (ownerStatus == null) {
			// A partially-failed signup: the workspace exists but no owner membership was created.
			when(tenantUserService.findByRole(eq(tenantId), eq(TenantRole.OWNER), anyInt(), anyInt()))
					.thenReturn(List.of());
		} else {
			TenantUser existingOwner = mock(TenantUser.class);
			when(existingOwner.getStatus()).thenReturn(ownerStatus);
			when(tenantUserService.findByRole(eq(tenantId), eq(TenantRole.OWNER), anyInt(), anyInt()))
					.thenReturn(List.of(existingOwner));
		}
		when(credentialsStore.existsByEmail(tenantId, email)).thenReturn(false);
		when(tenantUserService.acceptInvitation(anyString(), anyString(), anyString(),
				eq(TenantRole.OWNER), isNull())).thenReturn(mock(TenantUser.class));
		when(credentialsStore.create(tenantId, email, "encoded")).thenReturn(true);

		if (shouldResume) {
			TenantDetails result = service.signup(request(tenantId, email, "s3cr3t!9"));
			assertThat(result.tenantId()).isEqualTo(tenantId);
			verify(tenantUserService).acceptInvitation(eq(tenantId), anyString(), eq(email),
					eq(TenantRole.OWNER), isNull());
			verify(credentialsStore).create(tenantId, email, "encoded");
		} else {
			assertThatThrownBy(() -> service.signup(request(tenantId, email, "s3cr3t!9")))
					.isInstanceOf(SignupException.class)
					.hasMessageContaining("already exists");
			verify(tenantUserService, never()).acceptInvitation(anyString(), anyString(), anyString(),
					any(), any());
			verify(credentialsStore, never()).create(anyString(), anyString(), anyString());
		}
	}

	// ── Slug generation ───────────────────────────────────────────────────────

	@Test
	void slugify_alwaysProducesValidTenantIdentifier() {
		assertThat(TenantSlugs.slugify("Acme Corp!")).isEqualTo("acme-corp");
		assertThat(TenantSlugs.slugify("---Acme---")).isEqualTo("acme");
		assertThat(TenantIdentifiers.isValid(TenantSlugs.slugify("!!!"))).isTrue();
		assertThat(TenantIdentifiers.isValid(TenantSlugs.slugify("a"))).isTrue();
		assertThat(TenantIdentifiers.isValid(TenantSlugs.slugify(null))).isTrue();

		String longName = "Very Long Company Name ".repeat(10) + "---";
		String longSlug = TenantSlugs.slugify(longName);
		assertThat(longSlug.length()).isLessThanOrEqualTo(64);
		assertThat(TenantIdentifiers.isValid(longSlug)).isTrue();
		assertThat(longSlug).doesNotStartWith("-").doesNotEndWith("-");
	}
}

package com.holonplatform.multitenant.admin.lifecycle;

import com.holonplatform.multitenant.lifecycle.TenantLifecycleSnapshot;

import java.util.List;
import java.util.Optional;

/**
 * Operator-facing API for the tenant offboarding workflow.
 *
 * <h2>State machine</h2>
 * <p>The persisted state follows {@link com.holonplatform.multitenant.lifecycle.OffboardingState}:
 * {@code ACTIVE -> SUSPENDING/TERMINATING -> TERMINATED}. Every operation is idempotent:
 * repeating it after success returns the current snapshot, and interrupting it between
 * persisted steps leaves a {@code TERMINATING} record that the reconciler resumes.
 *
 * <h2>Authorization</h2>
 * <p>Every method is a platform-level control-plane operation and calls
 * {@link com.holonplatform.multitenant.admin.service.TenantAdminAuthorizer#authorize(String)}
 * before touching the tenant registry. The scheduled reconciler is not part of this interface,
 * so it cannot be invoked by an unauthorized caller.
 */
public interface TenantOffboardingService {

	/**
	 * Transitions an active tenant into {@code SUSPENDING}: access is blocked immediately
	 * ({@code TenantStatus.SUSPENDED}) while data remains intact, and the tenant may still be
	 * terminated later with {@link #terminate(TenantOffboardingRequest)}. Repeating the call
	 * while already {@code SUSPENDING} is an idempotent no-op.
	 *
	 * @param tenantId the tenant to suspend for offboarding; must not be null
	 * @param reason   optional free-text reason recorded for audit
	 * @return the current lifecycle snapshot
	 * @throws IllegalStateException if the tenant is already {@code TERMINATING} or {@code TERMINATED}
	 */
	TenantLifecycleSnapshot suspend(String tenantId, String reason);

	/**
	 * Begins (or resumes) termination of the given tenant: enters {@code TERMINATING}, runs the
	 * configured data export step, then records {@code TERMINATED} with a tombstone and the
	 * retention deadline. Once the retention window elapses the reconciler applies the configured
	 * {@link com.holonplatform.multitenant.lifecycle.DataDisposition}.
	 *
	 * <p>Idempotent: terminating an already {@code TERMINATED} tenant returns the existing
	 * snapshot without exporting again; terminating a {@code TERMINATING} tenant resumes from the
	 * recorded stage.
	 *
	 * @param request termination parameters; must not be null
	 * @return the resulting lifecycle snapshot (at least {@code TERMINATED} unless export failed)
	 * @throws TenantOffboardingException if a required export or another step fails; the record
	 *                                    remains {@code TERMINATING} for a later retry
	 */
	TenantLifecycleSnapshot terminate(TenantOffboardingRequest request);

	/**
	 * Resumes an interrupted termination synchronously. If the tenant is not
	 * {@code TERMINATING}, returns its current lifecycle snapshot unchanged.
	 *
	 * @param tenantId the tenant identifier; must not be null
	 * @return the current lifecycle snapshot
	 */
	TenantLifecycleSnapshot resume(String tenantId);

	/**
	 * Returns the recorded lifecycle snapshot for the tenant, or empty if no offboarding
	 * workflow has ever been recorded (the tenant is operating normally). Also empty if the
	 * tenant does not exist.
	 *
	 * @param tenantId the tenant identifier; must not be null
	 */
	Optional<TenantLifecycleSnapshot> status(String tenantId);

	/**
	 * Returns {@code true} when the tenant id is tombstoned because of a completed termination.
	 * A tombstoned id cannot be onboarded again.
	 *
	 * @param tenantId the tenant identifier; must not be null
	 */
	boolean isTombstoned(String tenantId);

	/**
	 * Returns the durable evidence recorded for the tenant's offboarding, oldest first.
	 *
	 * <p>The per-tenant {@code tenant_lifecycle_event} table is dropped together with the tenant
	 * schema, so what offboarding actually did (which checkpoints ran, how many participants
	 * erased data, which tables were left uncovered) is recorded on the platform tenant record
	 * and survives the tombstone scrub. Each entry is a compact {@code PHASE|timestamp|details}
	 * string with no personal data.
	 *
	 * <p>Defaults to an empty list so existing custom implementations keep compiling.
	 *
	 * @param tenantId the tenant identifier; must not be null
	 * @return the recorded entries oldest-first; never null
	 */
	default List<String> evidence(String tenantId) {
		return List.of();
	}
}

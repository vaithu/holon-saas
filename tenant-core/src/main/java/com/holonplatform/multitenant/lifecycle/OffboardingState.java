package com.holonplatform.multitenant.lifecycle;

/**
 * Explicit state machine for tenant offboarding.
 *
 * <h2>Why this is separate from {@link com.holonplatform.multitenant.TenantStatus}</h2>
 * <p>{@code TenantStatus} is the coarse access-control status checked on every request
 * ({@code PROVISIONING}, {@code ACTIVE}, {@code SUSPENDED}, {@code DELETED}). Offboarding needs
 * to distinguish <em>why</em> a tenant is blocked and how far an irreversible workflow got, so a
 * crash mid-termination can be resumed instead of leaving a tenant permanently half-deleted.
 * The existing status enum is kept unchanged (public API is add-only); the lifecycle state is
 * stored alongside it and maps onto it:
 * <ul>
 *   <li>{@link #ACTIVE} → {@code TenantStatus.ACTIVE}</li>
 *   <li>{@link #SUSPENDING} and {@link #TERMINATING} → {@code TenantStatus.SUSPENDED} (blocked, data retained)</li>
 *   <li>{@link #TERMINATED} → {@code TenantStatus.DELETED} (tombstoned; purge happens after retention)</li>
 * </ul>
 *
 * <p>Allowed transitions: {@code ACTIVE -> SUSPENDING}, {@code ACTIVE -> TERMINATING},
 * {@code SUSPENDING -> TERMINATING}, {@code TERMINATING -> TERMINATED}. A self-transition is
 * accepted as an idempotent no-op; every other transition throws.
 */
public enum OffboardingState {

	/** Tenant is operating normally and no offboarding workflow has started. */
	ACTIVE,

	/**
	 * Offboarding has been initiated but termination has not been requested yet. The tenant is
	 * already blocked ({@code SUSPENDED}), giving an operator a window to export data or reverse
	 * the decision before the irreversible steps.
	 */
	SUSPENDING,

	/**
	 * Termination has been requested and is in progress: data export, then tombstoning. The
	 * recorded stage in {@link OffboardingStage} makes this resumable after a crash.
	 */
	TERMINATING,

	/**
	 * Termination completed: the tenant id is tombstoned and access is blocked. Data is purged
	 * or anonymised once the retention window recorded on the lifecycle record has elapsed.
	 */
	TERMINATED;

	/** Returns {@code true} for the absorbing, terminal state. */
	public boolean isTerminal() {
		return this == TERMINATED;
	}

	/**
	 * Returns whether a transition from this state to {@code target} is legal. Self-transitions
	 * are legal so callers can retry an already-applied transition without special-casing.
	 */
	public boolean canTransitionTo(OffboardingState target) {
		if (target == null) {
			return false;
		}
		if (this == target) {
			return true;
		}
		return switch (this) {
			case ACTIVE -> target == SUSPENDING || target == TERMINATING;
			case SUSPENDING -> target == TERMINATING;
			case TERMINATING -> target == TERMINATED;
			case TERMINATED -> false;
		};
	}

	/**
	 * Validates and returns {@code target}.
	 *
	 * @throws IllegalStateException if the transition is not legal
	 */
	public OffboardingState transitionTo(OffboardingState target) {
		if (!canTransitionTo(target)) {
			throw new IllegalStateException(
					"Illegal tenant offboarding transition: " + this + " -> " + target);
		}
		return target;
	}
}

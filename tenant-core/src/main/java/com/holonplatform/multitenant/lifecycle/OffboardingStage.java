package com.holonplatform.multitenant.lifecycle;

/**
 * Progress checkpoints inside the {@link OffboardingState#TERMINATING} and
 * {@link OffboardingState#TERMINATED} states.
 *
 * <p>Each irreversible step records the checkpoint it reached before moving on, so a process
 * crash between the step and the next state transition leaves a record the reconciler can
 * resume from. Steps are ordered by declaration; use {@link #isAtLeast(OffboardingStage)} rather
 * than comparing ordinals by hand.
 */
public enum OffboardingStage {

	/** Workflow requested; nothing external has been produced yet. */
	REQUESTED,

	/** Data export (if required) completed and its location recorded on the lifecycle record. */
	EXPORTED,

	/** Termination recorded and tombstoned; waiting for the retention window before data disposition. */
	TERMINATED,

	/** Deletion (purgers) or anonymisation (anonymisers) completed. */
	DISPOSITION_APPLIED,

	/** Tenant schema dropped (deletion disposition only). */
	SCHEMA_DROPPED,

	/** All offboarding work completed. Terminal checkpoint. */
	COMPLETED;

	/**
	 * Returns {@code true} when this checkpoint is at or beyond {@code other}.
	 */
	public boolean isAtLeast(OffboardingStage other) {
		return other != null && ordinal() >= other.ordinal();
	}
}

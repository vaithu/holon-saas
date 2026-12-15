package com.holonplatform.multitenant.audit;

/**
 * Alerting SPI invoked when an audit entry with {@link AuditSeverity#CRITICAL} is written.
 *
 * <p>The framework's default ({@code LoggingCriticalAuditNotifier}, registered by
 * {@code TenantAuditAutoConfiguration}) logs the entry at ERROR level. Applications that page
 * an on-call engineer, post to a chat channel or forward to a SIEM register their own bean of
 * this type and the default backs off.
 *
 * <h2>Failure isolation</h2>
 * <p>A notifier is called after the audit row has been saved, inside the caller's transaction.
 * An exception it throws is caught and logged by the audit service: the entry is the durable
 * record and must not be rolled back because a pager endpoint is unreachable. Implementations
 * that need retry semantics should enqueue and retry on their own side.
 *
 * @since 1.1.0
 */
@FunctionalInterface
public interface CriticalAuditNotifier {

	/**
	 * Called for every successfully written CRITICAL audit entry.
	 *
	 * @param entry the persisted entry; never null
	 */
	void onCriticalEntry(AuditEntry entry);

	/**
	 * A notifier that does nothing. Useful in tests and for explicitly disabling alerting.
	 */
	static CriticalAuditNotifier noop() {
		return entry -> {
			// intentionally empty
		};
	}
}

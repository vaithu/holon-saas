package com.holonplatform.multitenant.audit;

/**
 * Alerting SPI invoked when an audit entry with {@link AuditSeverity#CRITICAL} is written.
 *
 * <p>The framework's default ({@code LoggingCriticalAuditNotifier}, registered by
 * {@code TenantAuditAutoConfiguration}) logs the entry at ERROR level. Applications that page
 * an on-call engineer, post to a chat channel or forward to a SIEM register their own bean of
 * this type and the default backs off.
 *
 * <h2>When it is called</h2>
 * <p>A notifier is called after the transaction that wrote the audit entry has committed (or
 * immediately when no transaction is active), so an entry whose transaction rolls back never
 * pages. An exception it throws is caught and logged by the audit service: the entry is already
 * committed and is the durable record, and must not surface as a failure of the operation it was
 * supposed to alert about. Implementations that need retry semantics should enqueue and retry on
 * their own side.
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

package com.holonplatform.multitenant.admin.console;

import java.math.BigDecimal;
import java.time.Instant;

import com.holonplatform.multitenant.TenantPlan;

/**
 * A plan upgrade bought through the checkout, as the console shows it. Deliberately free of
 * billing types: the billing module is an optional dependency.
 *
 * @param invoiceId the invoice that pays for the upgrade; also the upgrade's own id
 * @param tenantId  the tenant
 * @param fromPlan  the plan being left
 * @param toPlan    the plan being taken
 * @param status    {@code PENDING} while the invoice is unpaid, {@code APPLIED} once the plan was switched
 * @param netDue    the prorated amount the invoice was raised for
 * @param currency  the ISO currency code of {@code netDue}
 * @param createdAt when the checkout was started
 * @param appliedAt when the plan was switched, or null while pending
 */
public record PlanUpgradeSummary(String invoiceId, String tenantId, TenantPlan fromPlan, TenantPlan toPlan,
		String status, BigDecimal netDue, String currency, Instant createdAt, Instant appliedAt) {

	/** Whether the plan has not been switched yet because the invoice is still unpaid. */
	public boolean isPending() {
		return "PENDING".equals(status);
	}
}

package com.holonplatform.multitenant.admin.console;

import com.holonplatform.multitenant.TenantPlan;

/**
 * The result of a plan change that was actually carried out.
 *
 * @param plan      the plan the tenant is on now
 * @param proration the proration that was applied, or null when the plan did not change
 * @param invoiceId the invoice raised for a positive net due, or null when none was due
 */
public record PlanChangeOutcome(TenantPlan plan, PlanChangePreview proration, String invoiceId) {
}

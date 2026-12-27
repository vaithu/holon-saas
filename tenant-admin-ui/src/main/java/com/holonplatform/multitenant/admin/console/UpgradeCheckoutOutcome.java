package com.holonplatform.multitenant.admin.console;

/**
 * A started upgrade checkout: the pending upgrade, the invoice raised for it and the proration
 * behind both.
 *
 * <p>The plan is <em>not</em> changed by this: it is switched when the invoice is paid.
 *
 * @param upgrade   the pending upgrade the payment will apply
 * @param invoice   the invoice raised for it
 * @param proration the proration the invoice was raised from
 */
public record UpgradeCheckoutOutcome(PlanUpgradeSummary upgrade, InvoiceSummary invoice, PlanChangePreview proration) {
}

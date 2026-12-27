package com.holonplatform.multitenant.admin.console;

/**
 * What an upgrade to a plan would cost through the checkout, computed before anything is written.
 *
 * <p>The money is the platform's own proration ({@link PlanChangePreview}); this record adds the
 * one thing the checkout decides on top of it: whether the change can be bought here at all. The
 * checkout sells upgrades only, so a downgrade comes back with {@code payable} false and a
 * {@code refusal} that says where to make that change instead.
 *
 * @param proration what the change costs, as the platform prorated it
 * @param payable   whether the checkout can raise an invoice for this change
 * @param refusal   why it cannot, or null when it can
 */
public record UpgradePreview(PlanChangePreview proration, boolean payable, String refusal) {
}

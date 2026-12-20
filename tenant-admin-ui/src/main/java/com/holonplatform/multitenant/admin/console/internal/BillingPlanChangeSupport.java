package com.holonplatform.multitenant.admin.console.internal;

import java.math.RoundingMode;
import java.time.Instant;
import java.util.Optional;

import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.admin.console.PlanChangeOutcome;
import com.holonplatform.multitenant.admin.console.PlanChangePreview;
import com.holonplatform.multitenant.admin.console.SubscriptionSummary;
import com.holonplatform.multitenant.billing.Subscription;
import com.holonplatform.multitenant.billing.SubscriptionLifecycleService;
import com.holonplatform.multitenant.billing.TenantBillingService;
import com.holonplatform.multitenant.billing.pricing.PlanPrice;
import com.holonplatform.multitenant.billing.pricing.PlanPriceProvider;
import com.holonplatform.multitenant.billing.proration.ProrationCalculator;
import com.holonplatform.multitenant.billing.proration.ProrationResult;
import com.holonplatform.multitenant.permissions.SystemPermissionContext;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Billing-backed {@link PlanChangeSupport}.
 *
 * <h2>Why the plan change runs as a system call</h2>
 * <p>{@code changePlanWithProration} carries {@code @RequiresPermission({"BILLING_MANAGE", "ADMIN"})},
 * which is answered from the tenant's own permission set. An operator has no tenant-bound
 * permissions - they act on the control plane - so the call would always be denied. The console has
 * already authorized the operator through the console authorizer (a platform-admin check by
 * default), and enters {@link SystemPermissionContext} explicitly for this one call: that is the
 * platform's sanctioned way to run a permission-guarded method on behalf of an authorized system
 * caller, and it lasts exactly as long as the call.
 */
class BillingPlanChangeSupport implements PlanChangeSupport {

	private static final Logger log = LoggerFactory.getLogger(BillingPlanChangeSupport.class);

	private final TenantBillingService billingService;
	private final SubscriptionLifecycleService lifecycleService;
	private final PlanPriceProvider priceProvider;
	private final RoundingMode roundingMode;

	BillingPlanChangeSupport(TenantBillingService billingService, SubscriptionLifecycleService lifecycleService,
			PlanPriceProvider priceProvider, RoundingMode roundingMode) {
		this.billingService = billingService;
		this.lifecycleService = lifecycleService;
		this.priceProvider = priceProvider;
		this.roundingMode = roundingMode != null ? roundingMode : RoundingMode.HALF_UP;
	}

	@Override
	public boolean available() {
		return billingService != null && lifecycleService != null;
	}

	@Override
	public Optional<SubscriptionSummary> subscription(String tenantId) {
		return billingService.findByTenant(tenantId).map(BillingPlanChangeSupport::summary);
	}

	@Override
	public Optional<PlanChangePreview> preview(String tenantId, TenantPlan newPlan) {
		Optional<Subscription> current = billingService.findByTenant(tenantId);
		if (current.isEmpty()) {
			return Optional.empty();
		}
		Subscription subscription = current.get();
		if (!subscription.status().canChangePlan()) {
			return Optional.empty();
		}
		if (priceProvider == null) {
			log.debug("No PlanPriceProvider: refusing to preview a proration for tenant '{}'", tenantId);
			return Optional.empty();
		}
		Optional<PlanPrice> oldPrice = priceProvider.priceFor(tenantId, subscription.plan());
		Optional<PlanPrice> newPrice = priceProvider.priceFor(tenantId, newPlan);
		if (oldPrice.isEmpty() || newPrice.isEmpty()
				|| !oldPrice.get().currency().equalsIgnoreCase(newPrice.get().currency())
				|| subscription.periodStart() == null || subscription.periodEnd() == null) {
			return Optional.empty();
		}
		try {
			ProrationResult proration = ProrationCalculator.calculate(tenantId, subscription.plan(), newPlan,
					oldPrice.get().amount(), newPrice.get().amount(), oldPrice.get().currency(),
					subscription.periodStart(), subscription.periodEnd(), Instant.now(), roundingMode);
			return Optional.of(toPreview(proration, subscription.status().name()));
		} catch (IllegalArgumentException e) {
			// A period that has already ended, or a change at the very end of it: nothing to prorate.
			log.debug("Cannot preview a plan change for tenant '{}': {}", tenantId, e.getMessage());
			return Optional.empty();
		}
	}

	@Override
	public PlanChangeOutcome change(String tenantId, TenantPlan newPlan) {
		SubscriptionLifecycleService.PlanChangeResult result = SystemPermissionContext
				.callAsSystem(() -> lifecycleService.changePlanWithProration(tenantId, newPlan, Instant.now()));
		PlanChangePreview proration = result.proration() == null ? null
				: toPreview(result.proration(), result.subscription().status().name());
		String invoiceId = result.prorationInvoice() == null ? null : result.prorationInvoice().invoiceId();
		return new PlanChangeOutcome(result.subscription().plan(), proration, invoiceId);
	}

	private static SubscriptionSummary summary(Subscription subscription) {
		return new SubscriptionSummary(subscription.tenantId(), subscription.plan(), subscription.status().name(),
				subscription.periodStart(), subscription.periodEnd(), subscription.trialEnd(),
				subscription.cancelledAt());
	}

	private static PlanChangePreview toPreview(ProrationResult proration, String subscriptionStatus) {
		return new PlanChangePreview(proration.tenantId(), proration.fromPlan(), proration.toPlan(),
				subscriptionStatus, proration.periodStart(), proration.periodEnd(), proration.effectiveAt(),
				proration.oldPlanPrice(), proration.newPlanPrice(), proration.creditAmount(),
				proration.chargeAmount(), proration.netDue(), proration.currency());
	}
}

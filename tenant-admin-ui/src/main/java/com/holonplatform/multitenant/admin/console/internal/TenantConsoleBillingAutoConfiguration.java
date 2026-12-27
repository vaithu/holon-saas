package com.holonplatform.multitenant.admin.console.internal;

import java.math.RoundingMode;

import com.holonplatform.multitenant.billing.SubscriptionLifecycleService;
import com.holonplatform.multitenant.billing.TenantBillingService;
import com.holonplatform.multitenant.billing.checkout.PlanUpgradeCheckoutService;
import com.holonplatform.multitenant.billing.config.TenantBillingProperties;
import com.holonplatform.multitenant.billing.dunning.DunningService;
import com.holonplatform.multitenant.billing.internal.InvoiceLineItemDatastoreHelper;
import com.holonplatform.multitenant.billing.payment.PaymentCollectionService;
import com.holonplatform.multitenant.billing.pricing.PlanPriceProvider;
import com.holonplatform.multitenant.billing.receipt.PaymentReceiptService;
import com.holonplatform.multitenant.billing.refund.PaymentRefundService;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/**
 * The billing half of the console: plan changes with proration and the subscription panel.
 *
 * <p>Kept apart from {@link TenantConsoleAutoConfiguration} because billing is an optional
 * dependency: this class is only loaded when the billing types are on the classpath, so the
 * console itself never has to resolve them.
 */
@AutoConfiguration(afterName = { "com.holonplatform.multitenant.billing.config.TenantBillingAutoConfiguration",
		"com.holonplatform.multitenant.billing.config.TenantBillingMeteringAutoConfiguration",
		"com.holonplatform.multitenant.admin.console.internal.TenantConsoleAutoConfiguration" })
@ConditionalOnClass({ TenantBillingService.class, SubscriptionLifecycleService.class,
		PlanUpgradeCheckoutService.class, PaymentReceiptService.class, PaymentRefundService.class,
		DunningService.class })
@ConditionalOnProperty(prefix = "holon.tenant.console", name = "plan-change-enabled", havingValue = "true",
		matchIfMissing = true)
public class TenantConsoleBillingAutoConfiguration {

	@Bean
	@ConditionalOnMissingBean(PlanChangeSupport.class)
	@ConditionalOnBean({ TenantBillingService.class, SubscriptionLifecycleService.class })
	public PlanChangeSupport billingPlanChangeSupport(TenantBillingService billingService,
			SubscriptionLifecycleService lifecycleService, ObjectProvider<PlanPriceProvider> priceProvider,
			ObjectProvider<TenantBillingProperties> billingProperties) {
		TenantBillingProperties properties = billingProperties.getIfAvailable();
		RoundingMode rounding = properties != null ? properties.getRoundingMode() : RoundingMode.HALF_UP;
		return new BillingPlanChangeSupport(billingService, lifecycleService, priceProvider.getIfAvailable(), rounding);
	}

	/**
	 * The subscription and invoice half of the console. It needs only {@code TenantBillingService},
	 * so an application that keeps plan changes to tenant admins (and switches the console's plan
	 * change off) still gets the subscription panel, its invoices and the cancellation.
	 */
	@Bean
	@ConditionalOnMissingBean(BillingSupport.class)
	@ConditionalOnBean(TenantBillingService.class)
	public BillingSupport tenantBillingSupport(TenantBillingService billingService) {
		return new TenantBillingSupport(billingService);
	}

	/**
	 * The upgrade checkout, payment and receipt half of the console.
	 *
	 * <p>It needs the checkout and receipt services of the billing module; the payment collection
	 * service is optional, because an application may configure no gateway at all - the screen then
	 * says that nothing can be charged instead of failing to start.
	 */
	@Bean
	@ConditionalOnMissingBean(UpgradeCheckoutSupport.class)
	@ConditionalOnBean({ PlanUpgradeCheckoutService.class, PaymentReceiptService.class,
			InvoiceLineItemDatastoreHelper.class })
	public UpgradeCheckoutSupport billingUpgradeCheckoutSupport(PlanUpgradeCheckoutService checkoutService,
			ObjectProvider<PaymentCollectionService> paymentCollection, PaymentReceiptService receiptService,
			InvoiceLineItemDatastoreHelper lineItemHelper) {
		return new BillingUpgradeCheckoutSupport(checkoutService, paymentCollection.getIfAvailable(), receiptService,
				lineItemHelper);
	}

	/**
	 * The payment-method and refund half of the console. It needs the refund service - which is
	 * itself only registered when a gateway and the receipt table exist - so an application that
	 * records no refunds gets no refund actions rather than ones that cannot work.
	 */
	@Bean
	@ConditionalOnMissingBean(PaymentOperationsSupport.class)
	@ConditionalOnBean({ PaymentRefundService.class, PaymentCollectionService.class })
	public PaymentOperationsSupport billingPaymentOperationsSupport(PaymentCollectionService paymentCollection,
			PaymentRefundService refundService) {
		return new BillingPaymentOperationsSupport(paymentCollection, refundService);
	}

	/**
	 * The dunning half of the console. Dunning is optional inside billing too: an application that
	 * switches it off gets no dunning panel rather than an empty one.
	 */
	@Bean
	@ConditionalOnMissingBean(DunningSupport.class)
	@ConditionalOnBean(DunningService.class)
	public DunningSupport billingDunningSupport(DunningService dunningService) {
		return new BillingDunningSupport(dunningService);
	}
}

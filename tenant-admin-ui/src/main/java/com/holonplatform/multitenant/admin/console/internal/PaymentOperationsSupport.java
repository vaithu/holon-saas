package com.holonplatform.multitenant.admin.console.internal;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import com.holonplatform.multitenant.admin.console.PaymentMethodForm;
import com.holonplatform.multitenant.admin.console.PaymentProfileSummary;
import com.holonplatform.multitenant.admin.console.PaymentRefundSummary;

/**
 * The payment-method and refund half of the console, behind a port that mentions no billing type.
 *
 * <p>Billing is an optional dependency, so {@link DefaultTenantConsoleService} must not name a
 * billing class: a class that references a missing type fails to verify the moment the JVM loads
 * the method that uses it. The implementation is created by
 * {@link TenantConsoleBillingAutoConfiguration}, which only exists when billing is on the
 * classpath.
 *
 * <p>Implementations are called with the tenant bound to the tenant context and no platform scope
 * active, because payment profiles and refunds live in the tenant's own schema.
 */
interface PaymentOperationsSupport {

	/** Whether the console can attach a payment method and refund at all. */
	boolean available();

	/**
	 * Creates the tenant's provider customer, or returns the one that already exists.
	 *
	 * @throws com.holonplatform.multitenant.billing.payment.PaymentGatewayException when no gateway
	 *         is configured or the provider refuses
	 */
	PaymentProfileSummary registerCustomer(String tenantId, String email, String name);

	/**
	 * Attaches a tokenised payment method to the tenant's provider customer and makes it the
	 * default method invoices are charged to.
	 *
	 * @throws com.holonplatform.multitenant.billing.payment.PaymentGatewayException when the tenant
	 *         has no provider customer yet, or the provider refuses
	 */
	PaymentProfileSummary attachPaymentMethod(String tenantId, PaymentMethodForm form);

	/** Every refund of one invoice, in the order they were requested. */
	List<PaymentRefundSummary> refunds(String tenantId, String invoiceId);

	/**
	 * What can still be refunded for an invoice, or empty when it has no receipt or was settled
	 * without a provider charge.
	 */
	Optional<BigDecimal> refundableAmount(String tenantId, String invoiceId);

	/**
	 * Refunds part or all of a settled invoice and records the outcome.
	 *
	 * @throws com.holonplatform.multitenant.billing.TenantBillingException when the invoice cannot
	 *         be refunded, or the amount is more than what is still refundable
	 */
	PaymentRefundSummary refund(String tenantId, String invoiceId, BigDecimal amount, String idempotencyKey,
			String reason);
}

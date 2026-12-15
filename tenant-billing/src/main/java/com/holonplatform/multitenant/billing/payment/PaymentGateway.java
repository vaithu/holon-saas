package com.holonplatform.multitenant.billing.payment;

/**
 * Provider-neutral payment gateway SPI.
 *
 * <h2>Why an SPI and not a provider client</h2>
 * <p>The framework must not depend on a live payment network. This interface is the contract
 * every billing feature is written against (customer creation, payment-method attachment,
 * charging, refunding, subscription cancellation); an application plugs in its provider adapter
 * (for example a Stripe adapter) as a {@code PaymentGateway} bean. The framework ships only
 * {@link SandboxPaymentGateway}, which is explicitly non-production.
 *
 * <h2>Contract</h2>
 * <ul>
 *   <li><b>Fail closed.</b> A gateway must not report {@link ChargeStatus#SUCCEEDED} unless the
 *       provider confirmed the charge. When the outcome is ambiguous, return
 *       {@link ChargeStatus#UNKNOWN} or throw {@link PaymentGatewayException} — never guess.</li>
 *   <li><b>Idempotency.</b> {@link #charge(ChargeRequest)} and {@link #refund(RefundRequest)}
 *       must return the original result when called again with the same
 *       {@code idempotencyKey} and the same request. Reusing a key for a different request is a
 *       bug and must be rejected.</li>
 *   <li><b>Echo amounts.</b> Results carry the amount and currency the provider actually
 *       processed; callers reconcile them against the local invoice before marking it paid.</li>
 *   <li><b>No stored card data.</b> Payment-method tokens come from provider-side
 *       tokenisation; this SPI never accepts raw card numbers.</li>
 * </ul>
 *
 * <p>Implementations are expected to be thread-safe.
 */
public interface PaymentGateway {

    /**
     * Stable identifier of this provider (e.g. {@code "stripe"}, {@code "sandbox"}). Stored with
     * the tenant's payment profile so a provider change is detectable rather than silently
     * charging the wrong account.
     */
    String providerId();

    /**
     * Creates (or returns the existing) provider-side customer for the tenant. The operation is
     * idempotent per {@code tenantId} within the provider.
     *
     * @param request customer details; must not be null
     * @return the provider customer reference; never null
     * @throws PaymentGatewayException if the provider cannot be reached or refuses the request
     */
    PaymentCustomer createCustomer(CreateCustomerRequest request);

    /**
     * Attaches a tokenised payment method to a provider customer.
     *
     * @param request attachment details; must not be null
     * @return the stored payment method reference; never null
     * @throws PaymentGatewayException if the customer is unknown or attachment fails
     */
    PaymentMethod attachPaymentMethod(AttachPaymentMethodRequest request);

    /**
     * Attempts to charge a payment method.
     *
     * @param request charge details; must not be null
     * @return the charge result; never null. Callers must inspect {@link ChargeResult#status()},
     *         never assume success from the absence of an exception.
     * @throws PaymentGatewayException when the provider could not be contacted or the request is
     *                                 invalid; callers treat this as an unknown outcome
     */
    ChargeResult charge(ChargeRequest request);

    /**
     * Refunds a settled charge. Refunds must not exceed the original charge amount.
     *
     * @param request refund details; must not be null
     * @return the refund result; never null
     * @throws PaymentGatewayException on transport/configuration errors
     */
    RefundResult refund(RefundRequest request);

    /**
     * Cancels a provider-side subscription so it stops renewing at the provider. Must be
     * idempotent: cancelling an already-cancelled reference is a no-op.
     *
     * @param externalSubscriptionRef provider subscription reference; must not be null or blank
     * @throws PaymentGatewayException if the provider cannot be reached
     */
    void cancelSubscription(String externalSubscriptionRef);
}

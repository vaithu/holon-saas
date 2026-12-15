package com.holonplatform.multitenant.billing.payment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * In-memory <strong>sandbox</strong> implementation of {@link PaymentGateway}.
 *
 * <h2>NOT FOR PRODUCTION</h2>
 * <p>This class never contacts a payment network, never moves money, and fabricates provider
 * references. It exists so the framework's payment flow (attach method → charge → settle
 * invoice → refund) can be exercised end-to-end in tests and demos without a real provider
 * account. The auto-configuration only registers it when
 * {@code holon.tenant.billing.payment.sandbox-enabled=true} — by default no gateway bean is
 * registered and payment features fail closed with
 * {@link PaymentAttemptOutcome#NOT_CONFIGURED}.
 *
 * <h2>Simulated outcomes</h2>
 * <p>The outcome of a charge is derived from the payment-method token passed to
 * {@link #attachPaymentMethod(AttachPaymentMethodRequest)}:
 * <ul>
 *   <li>token containing {@code "decline"} → {@link ChargeStatus#DECLINED};</li>
 *   <li>token containing {@code "unknown"} → {@link ChargeStatus#UNKNOWN};</li>
 *   <li>token containing {@code "pending"} → {@link ChargeStatus#PENDING};</li>
 *   <li>anything else → {@link ChargeStatus#SUCCEEDED}.</li>
 * </ul>
 * This makes the "unknown never marks anything paid" path testable without mocking the SPI.
 *
 * <p>All operations are idempotent by key/tenant as required by the SPI contract, and the class
 * is thread-safe (concurrent maps + atomic counters).
 */
public class SandboxPaymentGateway implements PaymentGateway {

    public static final String PROVIDER_ID = "sandbox";

    private final Map<String, PaymentCustomer> customersByTenant = new ConcurrentHashMap<>();
    private final Set<String> customerRefs = ConcurrentHashMap.newKeySet();
    private final Map<String, PaymentMethod> methodsByRef = new ConcurrentHashMap<>();
    private final Map<String, String> tokensByMethodRef = new ConcurrentHashMap<>();
    private final Map<String, ChargeResult> chargesByKey = new ConcurrentHashMap<>();
    private final Map<String, ChargeRequest> chargeRequestsByKey = new ConcurrentHashMap<>();
    private final Map<String, ChargeResult> chargesByProviderRef = new ConcurrentHashMap<>();
    private final Map<String, RefundResult> refundsByKey = new ConcurrentHashMap<>();
    private final Map<String, RefundRequest> refundRequestsByKey = new ConcurrentHashMap<>();
    private final Map<String, BigDecimal> refundedByChargeRef = new ConcurrentHashMap<>();
    private final Set<String> cancelledSubscriptions = ConcurrentHashMap.newKeySet();

    private final AtomicLong customerSequence = new AtomicLong();
    private final AtomicLong methodSequence = new AtomicLong();
    private final AtomicLong chargeSequence = new AtomicLong();
    private final AtomicLong refundSequence = new AtomicLong();

    @Override
    public String providerId() {
        return PROVIDER_ID;
    }

    @Override
    public PaymentCustomer createCustomer(CreateCustomerRequest request) {
        Objects.requireNonNull(request, "request must not be null");
        return customersByTenant.computeIfAbsent(request.tenantId(), tenantId -> {
            String ref = "sbx_cus_" + customerSequence.incrementAndGet();
            customerRefs.add(ref);
            return new PaymentCustomer(PROVIDER_ID, ref);
        });
    }

    @Override
    public PaymentMethod attachPaymentMethod(AttachPaymentMethodRequest request) {
        Objects.requireNonNull(request, "request must not be null");
        if (!customerRefs.contains(request.customerRef())) {
            throw new PaymentGatewayException("Unknown sandbox customer: " + request.customerRef());
        }
        String methodRef = "sbx_pm_" + methodSequence.incrementAndGet();
        tokensByMethodRef.put(methodRef, request.providerPaymentMethodToken().toLowerCase(java.util.Locale.ROOT));
        PaymentMethod method = new PaymentMethod(PROVIDER_ID, request.customerRef(), methodRef,
                request.type(), request.last4(), request.expMonth(), request.expYear());
        methodsByRef.put(methodRef, method);
        return method;
    }

    @Override
    public ChargeResult charge(ChargeRequest request) {
        Objects.requireNonNull(request, "request must not be null");
        ChargeResult existing = chargesByKey.get(request.idempotencyKey());
        if (existing != null) {
            ChargeRequest previous = chargeRequestsByKey.get(request.idempotencyKey());
            if (!request.equals(previous)) {
                throw new PaymentGatewayException(
                        "Idempotency key '" + request.idempotencyKey() + "' was already used for a different charge");
            }
            return existing;
        }
        PaymentMethod method = methodsByRef.get(request.paymentMethodRef());
        if (method == null) {
            throw new PaymentGatewayException("Unknown sandbox payment method: " + request.paymentMethodRef());
        }
        String token = tokensByMethodRef.getOrDefault(request.paymentMethodRef(), "");
        Instant now = Instant.now();
        ChargeResult result;
        if (token.contains("decline")) {
            result = new ChargeResult(ChargeStatus.DECLINED, null, request.amount(), request.currency(),
                    "card_declined", "Sandbox declined this payment method", now);
        } else if (token.contains("unknown")) {
            result = new ChargeResult(ChargeStatus.UNKNOWN, null, null, null,
                    "provider_timeout", "Sandbox simulated an ambiguous provider response", now);
        } else if (token.contains("pending")) {
            result = new ChargeResult(ChargeStatus.PENDING, null, request.amount(), request.currency(),
                    "pending", "Sandbox simulated a pending charge", now);
        } else {
            String chargeRef = "sbx_ch_" + chargeSequence.incrementAndGet();
            result = new ChargeResult(ChargeStatus.SUCCEEDED, chargeRef, request.amount(),
                    request.currency(), null, "Sandbox charge succeeded", now);
            chargesByProviderRef.put(chargeRef, result);
        }
        chargeRequestsByKey.put(request.idempotencyKey(), request);
        chargesByKey.put(request.idempotencyKey(), result);
        return result;
    }

    @Override
    public RefundResult refund(RefundRequest request) {
        Objects.requireNonNull(request, "request must not be null");
        RefundResult existing = refundsByKey.get(request.idempotencyKey());
        if (existing != null) {
            RefundRequest previous = refundRequestsByKey.get(request.idempotencyKey());
            if (!request.equals(previous)) {
                throw new PaymentGatewayException(
                        "Idempotency key '" + request.idempotencyKey() + "' was already used for a different refund");
            }
            return existing;
        }
        Instant now = Instant.now();
        ChargeResult charge = chargesByProviderRef.get(request.providerChargeRef());
        RefundResult result;
        if (charge == null) {
            result = new RefundResult(RefundStatus.FAILED, null, request.amount(), request.currency(),
                    "unknown_charge", "No settled sandbox charge with reference " + request.providerChargeRef(),
                    now);
        } else if (charge.amount()
                .subtract(refundedByChargeRef.getOrDefault(charge.providerChargeRef(), BigDecimal.ZERO))
                .subtract(request.amount()).signum() < 0) {
            result = new RefundResult(RefundStatus.FAILED, null, request.amount(), request.currency(),
                    "refund_exceeds_charge", "Refund would exceed the settled charge amount", now);
        } else {
            String refundRef = "sbx_re_" + refundSequence.incrementAndGet();
            result = new RefundResult(RefundStatus.SUCCEEDED, refundRef, request.amount(),
                    request.currency(), null, "Sandbox refund succeeded", now);
            refundedByChargeRef.merge(charge.providerChargeRef(), request.amount(), BigDecimal::add);
        }
        refundRequestsByKey.put(request.idempotencyKey(), request);
        refundsByKey.put(request.idempotencyKey(), result);
        return result;
    }

    @Override
    public void cancelSubscription(String externalSubscriptionRef) {
        Objects.requireNonNull(externalSubscriptionRef, "externalSubscriptionRef must not be null");
        if (externalSubscriptionRef.isBlank()) {
            throw new IllegalArgumentException("externalSubscriptionRef must not be blank");
        }
        cancelledSubscriptions.add(externalSubscriptionRef);
    }

    /**
     * Returns {@code true} if {@link #cancelSubscription(String)} was called for the reference.
     * Exposed for tests/demos only; not part of the SPI.
     */
    public boolean isSubscriptionCancelled(String externalSubscriptionRef) {
        return cancelledSubscriptions.contains(externalSubscriptionRef);
    }
}

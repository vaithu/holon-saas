package com.holonplatform.multitenant.billing.payment;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Unit tests for {@link SandboxPaymentGateway}: the reference implementation of the
 * {@link PaymentGateway} contract.
 *
 * <p>Besides proving the SPI works end-to-end without a payment network, these tests pin the
 * contract a real adapter must honour: idempotent charges/refunds keyed by the caller's
 * idempotency key, echoed amount/currency, and a declined/pending/unknown outcome that is never
 * reported as {@link ChargeStatus#SUCCEEDED}.
 */
class SandboxPaymentGatewayTest {

    private final SandboxPaymentGateway gateway = new SandboxPaymentGateway();

    private PaymentCustomer customer(String tenantId) {
        return gateway.createCustomer(new CreateCustomerRequest(tenantId, tenantId + "@example.com", tenantId));
    }

    private PaymentMethod attach(String customerRef, String token) {
        return gateway.attachPaymentMethod(new AttachPaymentMethodRequest(customerRef, token,
                PaymentMethodType.CARD, "4242", 12, 2030));
    }

    private ChargeRequest chargeRequest(String key, String customerRef, String methodRef,
            String amount, String token) {
        return new ChargeRequest(key, "acme", customerRef, methodRef, new BigDecimal(amount), "USD",
                "Subscription " + token, "inv-" + key);
    }

    @Test
    @DisplayName("identifies itself as the sandbox provider")
    void providerId_isSandbox() {
        assertThat(gateway.providerId()).isEqualTo(SandboxPaymentGateway.PROVIDER_ID);
        assertThat(gateway.providerId()).isEqualTo("sandbox");
    }

    @Test
    @DisplayName("customer creation is idempotent per tenant")
    void createCustomer_isIdempotentPerTenant() {
        PaymentCustomer first = customer("acme");
        PaymentCustomer second = customer("acme");
        PaymentCustomer other = customer("globex");

        assertThat(first).isEqualTo(second);
        assertThat(first.providerId()).isEqualTo("sandbox");
        assertThat(first.customerRef()).isNotBlank();
        assertThat(other.customerRef()).isNotEqualTo(first.customerRef());
    }

    @Test
    @DisplayName("attaching a payment method to an unknown customer fails")
    void attachPaymentMethod_unknownCustomer_throws() {
        assertThatThrownBy(() -> attach("sbx_cus_missing", "tok_visa"))
                .isInstanceOf(PaymentGatewayException.class)
                .hasMessageContaining("Unknown sandbox customer");
    }

    @Test
    @DisplayName("attaching a payment method returns a stored provider reference")
    void attachPaymentMethod_returnsPaymentMethod() {
        PaymentCustomer customer = customer("acme");

        PaymentMethod method = attach(customer.customerRef(), "tok_visa");

        assertThat(method.providerId()).isEqualTo("sandbox");
        assertThat(method.customerRef()).isEqualTo(customer.customerRef());
        assertThat(method.paymentMethodRef()).startsWith("sbx_pm_");
        assertThat(method.type()).isEqualTo(PaymentMethodType.CARD);
        assertThat(method.last4()).isEqualTo("4242");
        assertThat(method.expMonth()).isEqualTo(12);
        assertThat(method.expYear()).isEqualTo(2030);
    }

    @Test
    @DisplayName("a successful charge echoes the amount and currency and carries a charge reference")
    void charge_success_echoesAmountAndCurrency() {
        PaymentCustomer customer = customer("acme");
        PaymentMethod method = attach(customer.customerRef(), "tok_visa");

        ChargeResult result = gateway.charge(chargeRequest("inv-1", customer.customerRef(),
                method.paymentMethodRef(), "49.00", "tok_visa"));

        assertThat(result.status()).isEqualTo(ChargeStatus.SUCCEEDED);
        assertThat(result.isSettled()).isTrue();
        assertThat(result.amount()).isEqualByComparingTo("49.00");
        assertThat(result.currency()).isEqualTo("USD");
        assertThat(result.providerChargeRef()).startsWith("sbx_ch_");
        assertThat(result.failureCode()).isNull();
    }

    @Test
    @DisplayName("charging twice with the same idempotency key returns the original result")
    void charge_sameIdempotencyKey_returnsOriginalResult() {
        PaymentCustomer customer = customer("acme");
        PaymentMethod method = attach(customer.customerRef(), "tok_visa");
        ChargeRequest request = chargeRequest("inv-1", customer.customerRef(), method.paymentMethodRef(),
                "49.00", "tok_visa");

        ChargeResult first = gateway.charge(request);
        ChargeResult second = gateway.charge(request);

        assertThat(second).isEqualTo(first);
        assertThat(second.providerChargeRef()).isEqualTo(first.providerChargeRef());
    }

    @Test
    @DisplayName("reusing an idempotency key for a different amount is rejected, not silently charged")
    void charge_idempotencyKeyReuseWithDifferentRequest_throws() {
        PaymentCustomer customer = customer("acme");
        PaymentMethod method = attach(customer.customerRef(), "tok_visa");
        gateway.charge(chargeRequest("inv-1", customer.customerRef(), method.paymentMethodRef(),
                "49.00", "tok_visa"));

        assertThatThrownBy(() -> gateway.charge(chargeRequest("inv-1", customer.customerRef(),
                method.paymentMethodRef(), "50.00", "tok_visa")))
                .isInstanceOf(PaymentGatewayException.class)
                .hasMessageContaining("different charge");
    }

    @Test
    @DisplayName("a decline is reported as DECLINED and never as settled")
    void charge_declinedToken_returnsDeclined() {
        PaymentCustomer customer = customer("acme");
        PaymentMethod method = attach(customer.customerRef(), "tok_decline");

        ChargeResult result = gateway.charge(chargeRequest("inv-2", customer.customerRef(),
                method.paymentMethodRef(), "49.00", "tok_decline"));

        assertThat(result.status()).isEqualTo(ChargeStatus.DECLINED);
        assertThat(result.isSettled()).isFalse();
        assertThat(result.providerChargeRef()).isNull();
        assertThat(result.failureCode()).isEqualTo("card_declined");
    }

    @Test
    @DisplayName("an ambiguous provider response is UNKNOWN with no amount and no charge reference")
    void charge_unknownToken_returnsUnknown() {
        PaymentCustomer customer = customer("acme");
        PaymentMethod method = attach(customer.customerRef(), "tok_unknown");

        ChargeResult result = gateway.charge(chargeRequest("inv-3", customer.customerRef(),
                method.paymentMethodRef(), "49.00", "tok_unknown"));

        assertThat(result.status()).isEqualTo(ChargeStatus.UNKNOWN);
        assertThat(result.isSettled()).isFalse();
        assertThat(result.providerChargeRef()).isNull();
        assertThat(result.amount()).isNull();
        assertThat(result.currency()).isNull();
    }

    @Test
    @DisplayName("a pending charge is not settled yet")
    void charge_pendingToken_returnsPending() {
        PaymentCustomer customer = customer("acme");
        PaymentMethod method = attach(customer.customerRef(), "tok_pending");

        ChargeResult result = gateway.charge(chargeRequest("inv-4", customer.customerRef(),
                method.paymentMethodRef(), "49.00", "tok_pending"));

        assertThat(result.status()).isEqualTo(ChargeStatus.PENDING);
        assertThat(result.isSettled()).isFalse();
    }

    @Test
    @DisplayName("charging an unknown payment method fails instead of inventing a charge")
    void charge_unknownPaymentMethod_throws() {
        PaymentCustomer customer = customer("acme");

        assertThatThrownBy(() -> gateway.charge(chargeRequest("inv-5", customer.customerRef(),
                "sbx_pm_missing", "49.00", "tok_visa")))
                .isInstanceOf(PaymentGatewayException.class)
                .hasMessageContaining("Unknown sandbox payment method");
    }

    @Test
    @DisplayName("a refund of a settled charge succeeds and is capped at the charged amount")
    void refund_settledCharge_succeedsAndRespectsChargeAmount() {
        PaymentCustomer customer = customer("acme");
        PaymentMethod method = attach(customer.customerRef(), "tok_visa");
        ChargeResult charge = gateway.charge(chargeRequest("inv-6", customer.customerRef(),
                method.paymentMethodRef(), "49.00", "tok_visa"));

        RefundResult partial = gateway.refund(new RefundRequest("ref-1", "acme",
                charge.providerChargeRef(), new BigDecimal("20.00"), "USD", "goodwill"));
        RefundResult tooMuch = gateway.refund(new RefundRequest("ref-2", "acme",
                charge.providerChargeRef(), new BigDecimal("30.00"), "USD", "too much"));

        assertThat(partial.status()).isEqualTo(RefundStatus.SUCCEEDED);
        assertThat(partial.isSettled()).isTrue();
        assertThat(partial.providerRefundRef()).startsWith("sbx_re_");
        assertThat(partial.amount()).isEqualByComparingTo("20.00");
        assertThat(tooMuch.status()).isEqualTo(RefundStatus.FAILED);
        assertThat(tooMuch.failureCode()).isEqualTo("refund_exceeds_charge");
    }

    @Test
    @DisplayName("refunding an unknown charge fails rather than reporting success")
    void refund_unknownCharge_fails() {
        RefundResult result = gateway.refund(new RefundRequest("ref-3", "acme", "sbx_ch_missing",
                new BigDecimal("10.00"), "USD", null));

        assertThat(result.status()).isEqualTo(RefundStatus.FAILED);
        assertThat(result.failureCode()).isEqualTo("unknown_charge");
    }

    @Test
    @DisplayName("a refund replay returns the original result and rejects a changed amount")
    void refund_replay_isIdempotent() {
        PaymentCustomer customer = customer("acme");
        PaymentMethod method = attach(customer.customerRef(), "tok_visa");
        ChargeResult charge = gateway.charge(chargeRequest("inv-7", customer.customerRef(),
                method.paymentMethodRef(), "49.00", "tok_visa"));
        RefundRequest request = new RefundRequest("ref-4", "acme", charge.providerChargeRef(),
                new BigDecimal("10.00"), "USD", null);

        RefundResult first = gateway.refund(request);
        RefundResult second = gateway.refund(request);

        assertThat(second).isEqualTo(first);
        assertThatThrownBy(() -> gateway.refund(new RefundRequest("ref-4", "acme",
                charge.providerChargeRef(), new BigDecimal("11.00"), "USD", null)))
                .isInstanceOf(PaymentGatewayException.class)
                .hasMessageContaining("different refund");
    }

    @Test
    @DisplayName("cancelling a provider subscription is recorded and validated")
    void cancelSubscription_recordsReference() {
        gateway.cancelSubscription("sub_ext_1");

        assertThat(gateway.isSubscriptionCancelled("sub_ext_1")).isTrue();
        assertThat(gateway.isSubscriptionCancelled("sub_ext_2")).isFalse();
        assertThatIllegalArgumentException().isThrownBy(() -> gateway.cancelSubscription(" "));
        assertThatNullPointerException().isThrownBy(() -> gateway.cancelSubscription(null));
    }
}

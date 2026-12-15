package com.holonplatform.multitenant.billing;

import com.holonplatform.multitenant.billing.dunning.DunningState;
import com.holonplatform.multitenant.billing.payment.PaymentMethodType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the immutable copy helpers on the new billing entities.
 *
 * <p>Dunning and usage state transitions are expressed as copies rather than in-place mutation so
 * a caller can never observe a half-applied transition; these helpers carry the timestamps the
 * state machine relies on.
 */
class BillingEntityCopyTest {

    private static final Instant STARTED = Instant.parse("2025-01-01T00:00:00Z");
    private static final Instant LATER = STARTED.plusSeconds(3600);

    @Test
    @DisplayName("a usage record copy carries the new status and invoice id without touching the original")
    void usageRecord_withStatus_returnsCopy() {
        UsageRecord recorded = UsageRecord.builder("acme", "api_calls", new BigDecimal("10"))
                .usageId("u-1")
                .idempotencyKey("req-1")
                .build();

        UsageRecord invoiced = recorded.withStatus(UsageRecordStatus.INVOICED, "inv-1");

        assertThat(recorded.status()).isEqualTo(UsageRecordStatus.RECORDED);
        assertThat(recorded.invoiceId()).isNull();
        assertThat(invoiced.status()).isEqualTo(UsageRecordStatus.INVOICED);
        assertThat(invoiced.invoiceId()).isEqualTo("inv-1");
        assertThat(invoiced.usageId()).isEqualTo("u-1");
        assertThat(invoiced.idempotencyKey()).isEqualTo("req-1");
        assertThat(invoiced.quantity()).isEqualByComparingTo("10");
    }

    @Test
    @DisplayName("a dunning record entering grace sets state, grace end and next action to the same instant")
    void dunningRecord_withGrace_setsGraceAndNextAction() {
        DunningRecord retrying = new DunningRecord("acme", "inv-1", DunningState.RETRYING, 2,
                LATER, null, STARTED, STARTED, null, null, "card_declined");

        DunningRecord inGrace = retrying.withGrace(3, LATER, "retries exhausted", LATER);

        assertThat(inGrace.state()).isEqualTo(DunningState.GRACE);
        assertThat(inGrace.attempts()).isEqualTo(3);
        assertThat(inGrace.graceEndsAt()).isEqualTo(LATER);
        assertThat(inGrace.nextActionAt()).isEqualTo(LATER);
        assertThat(inGrace.resolvedAt()).isNull();
        assertThat(inGrace.lastFailureReason()).isEqualTo("retries exhausted");
        assertThat(inGrace.updatedAt()).isEqualTo(LATER);
    }

    @Test
    @DisplayName("suspending a dunning case stamps suspendedAt and keeps it terminal")
    void dunningRecord_withSuspended_stampsSuspendedAt() {
        DunningRecord inGrace = new DunningRecord("acme", "inv-1", DunningState.GRACE, 3,
                LATER, LATER, STARTED, STARTED, null, null, "card_declined");

        DunningRecord suspended = inGrace.withSuspended(LATER);

        assertThat(suspended.state()).isEqualTo(DunningState.SUSPENDED);
        assertThat(suspended.suspendedAt()).isEqualTo(LATER);
        assertThat(suspended.resolvedAt()).isNull();
        assertThat(suspended.graceEndsAt()).isEqualTo(LATER);
    }

    @Test
    @DisplayName("resolving a dunning case records RECOVERED and the resolution time")
    void dunningRecord_withResolved_recordsRecovery() {
        DunningRecord inGrace = new DunningRecord("acme", "inv-1", DunningState.GRACE, 3,
                LATER, LATER, STARTED, STARTED, null, null, "card_declined");

        DunningRecord recovered = inGrace.withResolved(LATER);

        assertThat(recovered.state()).isEqualTo(DunningState.RECOVERED);
        assertThat(recovered.resolvedAt()).isEqualTo(LATER);
        assertThat(recovered.suspendedAt()).isNull();
    }

    @Test
    @DisplayName("a retry copy advances the attempt counter and next action time")
    void dunningRecord_withRetry_advancesSchedule() {
        DunningRecord first = new DunningRecord("acme", "inv-1", DunningState.RETRYING, 1,
                STARTED, null, STARTED, STARTED, null, null, "card_declined");

        DunningRecord next = first.withRetry(2, LATER, "still declined", LATER);

        assertThat(next.attempts()).isEqualTo(2);
        assertThat(next.nextActionAt()).isEqualTo(LATER);
        assertThat(next.state()).isEqualTo(DunningState.RETRYING);
        assertThat(next.startedAt()).isEqualTo(STARTED);
        assertThat(next.lastFailureReason()).isEqualTo("still declined");
    }

    @Test
    @DisplayName("adopting a new invoice id keeps the case history and updates the timestamp")
    void dunningRecord_withInvoiceId_adoptsInvoice() {
        DunningRecord original = new DunningRecord("acme", "inv-1", DunningState.RETRYING, 1,
                STARTED, null, STARTED, STARTED, null, null, "card_declined");

        DunningRecord adopted = original.withInvoiceId("inv-2", LATER);

        assertThat(adopted.invoiceId()).isEqualTo("inv-2");
        assertThat(adopted.attempts()).isEqualTo(1);
        assertThat(adopted.startedAt()).isEqualTo(STARTED);
        assertThat(adopted.updatedAt()).isEqualTo(LATER);
    }

    @Test
    @DisplayName("attaching a payment method copies the profile and keeps the provider customer")
    void paymentProfile_withPaymentMethod_returnsUpdatedCopy() {
        PaymentProfile profile = new PaymentProfile("acme", "sandbox", "sbx_cus_1", null, null,
                null, null, null, STARTED);

        PaymentProfile updated = profile.withPaymentMethod("sbx_pm_1", PaymentMethodType.CARD,
                "4242", 12, 2030, LATER);

        assertThat(profile.paymentMethodRef()).isNull();
        assertThat(updated.providerId()).isEqualTo("sandbox");
        assertThat(updated.customerRef()).isEqualTo("sbx_cus_1");
        assertThat(updated.paymentMethodRef()).isEqualTo("sbx_pm_1");
        assertThat(updated.methodType()).isEqualTo(PaymentMethodType.CARD);
        assertThat(updated.last4()).isEqualTo("4242");
        assertThat(updated.expMonth()).isEqualTo(12);
        assertThat(updated.expYear()).isEqualTo(2030);
        assertThat(updated.updatedAt()).isEqualTo(LATER);
    }
}

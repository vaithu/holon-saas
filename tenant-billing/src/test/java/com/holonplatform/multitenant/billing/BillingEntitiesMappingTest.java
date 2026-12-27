package com.holonplatform.multitenant.billing;

import com.holonplatform.multitenant.testing.HolonEntityMappingValidator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Runs {@link HolonEntityMappingValidator} against every entity added by the billing &amp;
 * monetisation slice.
 *
 * <p>Holon's {@code BeanDatastoreHelper} introspects entities reflectively and only fails at
 * runtime — typically on the first real user action — when an entity's bean shape is wrong
 * (missing no-arg constructor, getter without a setter, an {@code @ElementCollection} that turns
 * into an inner join which drops the parent row when empty). This test turns those runtime
 * surprises into a build failure. The pre-existing {@code Invoice} and {@code Subscription}
 * entities are covered by the demo application's own mapping test.
 */
class BillingEntitiesMappingTest {

    @Test
    @DisplayName("all new billing entities are safe for Holon Datastore introspection")
    void allNewBillingEntities_areHolonDatastoreSafe() {
        HolonEntityMappingValidator.assertValid(
                UsageRecord.class,
                InvoiceLineItem.class,
                InvoiceNumberSequence.class,
                WebhookEventLog.class,
                PaymentProfile.class,
                DunningRecord.class,
                PaymentReceipt.class,
                PlanUpgrade.class,
                PaymentRefund.class);
    }
}

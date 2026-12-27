package com.holonplatform.multitenant.billing;

import jakarta.persistence.Entity;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every entity this module reads or writes through Holon's {@code BeanDatastoreHelper} has to carry
 * the entity name that path resolves: the simple class name, lower-cased.
 *
 * <p>Real bug this prevents: the metering entities used to declare prefixed names
 * ({@code @Entity(name = "billinginvoicesequence")} and its five siblings). Hibernate registers an
 * entity only under the name declared on it, while Holon's bean query builds its root from the
 * class, so every read and write through the module's own helpers failed at runtime with
 * {@code UnknownEntityException: Could not resolve root entity 'invoicenumbersequence'} - the
 * symptom was a plan change that priced itself correctly and then refused to raise its proration
 * invoice, because allocating the invoice number was the first thing to touch the sequence table.
 * {@code Subscription} and {@code Invoice} were unaffected only because their declared names
 * happened to coincide with the default.
 */
class BillingEntityNamesTest {

	@Test
	@DisplayName("every billing entity is named the way Holon's bean datastore resolves it")
	void everyEntityIsNamedForHolonsBeanDatastore() {
		List<Class<?>> entities = List.of(Subscription.class, Invoice.class, UsageRecord.class,
				InvoiceLineItem.class, InvoiceNumberSequence.class, WebhookEventLog.class, PaymentProfile.class,
				DunningRecord.class, PaymentReceipt.class, PlanUpgrade.class, PaymentRefund.class);
		for (Class<?> entity : entities) {
			Entity annotation = entity.getAnnotation(Entity.class);
			assertNotNull(annotation, entity.getName() + " is not annotated with @Entity");
			String declared = annotation.name();
			String resolved = entity.getSimpleName().toLowerCase(Locale.ROOT);
			assertTrue(declared == null || declared.isBlank() || declared.equals(resolved),
					entity.getSimpleName() + " declares the entity name '" + declared
							+ "', but Holon's bean datastore resolves '" + resolved
							+ "': every BeanDatastoreHelper query on it then fails with UnknownEntityException");
		}
	}
}

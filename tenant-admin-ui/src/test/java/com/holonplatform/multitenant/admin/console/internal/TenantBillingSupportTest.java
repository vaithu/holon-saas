package com.holonplatform.multitenant.admin.console.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.admin.console.InvoiceSummary;
import com.holonplatform.multitenant.billing.Invoice;
import com.holonplatform.multitenant.billing.InvoiceStatus;
import com.holonplatform.multitenant.billing.Subscription;
import com.holonplatform.multitenant.billing.SubscriptionStatus;
import com.holonplatform.multitenant.billing.TenantBillingService;

import org.junit.jupiter.api.Test;

/**
 * The adapter between the billing module and the console's own records.
 *
 * <p>What matters here is that no billing type leaves the module, and that the write - the one call
 * the platform guards with a tenant-bound permission - still reaches the service.
 */
class TenantBillingSupportTest {

	private final TenantBillingService billingService = mock(TenantBillingService.class);
	private final TenantBillingSupport support = new TenantBillingSupport(billingService);

	@Test
	void invoices_areTranslatedIntoTheConsolesOwnRecord() {
		Invoice invoice = mock(Invoice.class);
		when(invoice.invoiceId()).thenReturn("inv-1");
		when(invoice.tenantId()).thenReturn("acme");
		when(invoice.amountDue()).thenReturn(new BigDecimal("49.00"));
		when(invoice.currency()).thenReturn("EUR");
		when(invoice.status()).thenReturn(InvoiceStatus.OPEN);
		when(invoice.issuedAt()).thenReturn(Instant.parse("2026-01-01T00:00:00Z"));
		when(billingService.findInvoices("acme", 0, 2)).thenReturn(List.of(invoice));

		List<InvoiceSummary> invoices = support.invoices("acme", 0, 2);

		assertThat(invoices).singleElement().satisfies(summary -> {
			assertThat(summary.invoiceId()).isEqualTo("inv-1");
			assertThat(summary.status()).isEqualTo("OPEN");
			assertThat(summary.amountDue()).isEqualByComparingTo("49.00");
			// An unpaid invoice is reported as unpaid rather than as settled.
			assertThat(summary.paidAt()).isNull();
		});
	}

	@Test
	void aSubscriptionIsTranslatedAndTheCountIsTheModulesOwn() {
		Subscription subscription = mock(Subscription.class);
		when(subscription.tenantId()).thenReturn("acme");
		when(subscription.plan()).thenReturn(TenantPlan.PROFESSIONAL);
		when(subscription.status()).thenReturn(SubscriptionStatus.ACTIVE);
		when(billingService.findByTenant("acme")).thenReturn(Optional.of(subscription));
		when(billingService.countInvoices("acme")).thenReturn(3L);

		assertThat(support.subscription("acme")).isPresent();
		assertThat(support.subscription("acme").orElseThrow().status()).isEqualTo("ACTIVE");
		assertThat(support.invoiceCount("acme")).isEqualTo(3L);
	}

	@Test
	void cancel_returnsTheCancelledSubscription() {
		Subscription cancelled = mock(Subscription.class);
		when(cancelled.tenantId()).thenReturn("acme");
		when(cancelled.plan()).thenReturn(TenantPlan.PROFESSIONAL);
		when(cancelled.status()).thenReturn(SubscriptionStatus.CANCELLED);
		when(billingService.cancel("acme")).thenReturn(cancelled);

		assertThat(support.cancel("acme").status()).isEqualTo("CANCELLED");
		verify(billingService).cancel("acme");
	}

	@Test
	void anAdapterWithoutItsServiceIsNotAvailable() {
		assertThat(new TenantBillingSupport(null).available()).isFalse();
		assertThat(support.available()).isTrue();
	}
}

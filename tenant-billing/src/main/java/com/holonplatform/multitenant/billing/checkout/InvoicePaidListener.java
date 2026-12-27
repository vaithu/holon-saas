package com.holonplatform.multitenant.billing.checkout;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantDetailsLoader;
import com.holonplatform.multitenant.billing.Invoice;
import com.holonplatform.multitenant.billing.PaymentReceipt;
import com.holonplatform.multitenant.billing.PlanUpgrade;
import com.holonplatform.multitenant.billing.event.InvoicePaidEvent;
import com.holonplatform.multitenant.billing.internal.InvoiceDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.PaymentProfileDatastoreHelper;
import com.holonplatform.multitenant.billing.receipt.PaymentReceiptService;
import com.holonplatform.multitenant.permissions.SystemPermissionContext;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationListener;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * What happens when an invoice is paid: a pending plan upgrade is applied, and a receipt is
 * issued.
 *
 * <h2>Why it listens to one event</h2>
 * <p>Every path that settles an invoice publishes {@link InvoicePaidEvent} after commit, so the
 * upgrade is applied and the receipt issued whether the payment came from the console, a dunning
 * retry, a renewal or an inbound webhook - without any of those paths knowing about upgrades or
 * receipts.
 *
 * <h2>Its own transaction, its own scope</h2>
 * <p>The event is published after the settling transaction has committed, so this listener runs
 * in a new transaction ({@code REQUIRES_NEW}) with the tenant bound before it begins - the
 * framework's rule, because a transaction acquires its connection from the tenant-aware data
 * source when it starts. The billing writes are permission-guarded and there is no human
 * principal here, so they run in {@link SystemPermissionContext} for exactly this one event.
 *
 * <h2>It fails soft, on purpose</h2>
 * <p>A failure here never rolls the payment back: the money moved, and the invoice is paid. The
 * listener logs and leaves the upgrade {@code PENDING} (so it can be retried, and so an operator
 * can see that it is waiting) and no receipt is written for a payment whose upgrade could not be
 * applied - a receipt that says "plan upgrade" for an upgrade that did not happen would be a lie.
 * The receipt of an invoice with no upgrade is independent of anything else, so a failure to issue
 * it is logged and nothing else changes.
 */
public class InvoicePaidListener implements ApplicationListener<InvoicePaidEvent> {

    private static final Logger log = LoggerFactory.getLogger(InvoicePaidListener.class);

    private final TenantDetailsLoader tenantDetailsLoader;
    private final PlanUpgradeCheckoutService checkoutService;
    private final PaymentReceiptService receiptService;
    private final InvoiceDatastoreHelper invoiceHelper;
    private final PaymentProfileDatastoreHelper profileHelper;
    /** Null in a context with no transaction manager; the work then runs on the datastore's own handling. */
    private final TransactionTemplate requiresNew;

    /**
     * @param tenantDetailsLoader loads the tenant record; must not be null - without it the
     *                            listener cannot bind the tenant and does nothing
     * @param checkoutService     applies pending upgrades; must not be null
     * @param receiptService      issues receipts; must not be null
     * @param invoiceHelper       reads the settled invoice; must not be null
     * @param profileHelper       reads the tenant's payment profile for the provider id; must not be null
     * @param transactionManager  the application's transaction manager, or null in a unit-test
     *                            context
     */
    public InvoicePaidListener(TenantDetailsLoader tenantDetailsLoader,
            PlanUpgradeCheckoutService checkoutService, PaymentReceiptService receiptService,
            InvoiceDatastoreHelper invoiceHelper, PaymentProfileDatastoreHelper profileHelper,
            PlatformTransactionManager transactionManager) {
        this.tenantDetailsLoader = Objects.requireNonNull(tenantDetailsLoader,
                "tenantDetailsLoader must not be null");
        this.checkoutService = Objects.requireNonNull(checkoutService, "checkoutService must not be null");
        this.receiptService = Objects.requireNonNull(receiptService, "receiptService must not be null");
        this.invoiceHelper = Objects.requireNonNull(invoiceHelper, "invoiceHelper must not be null");
        this.profileHelper = Objects.requireNonNull(profileHelper, "profileHelper must not be null");
        if (transactionManager != null) {
            TransactionTemplate template = new TransactionTemplate(transactionManager);
            // The settling transaction has already committed by the time this runs; joining it
            // would write into a transaction that can no longer commit.
            template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            this.requiresNew = template;
        } else {
            this.requiresNew = null;
        }
    }

    @Override
    public void onApplicationEvent(InvoicePaidEvent event) {
        String tenantId = event.getTenantId();
        TenantDetails tenant;
        try {
            // The registry is platform data: loaded in platform scope, then bound for the
            // tenant-schema transaction below.
            tenant = TenantContext.callInPlatformScope(() -> tenantDetailsLoader.load(tenantId));
        } catch (RuntimeException ex) {
            log.error("Invoice '{}' of tenant '{}' was paid, but the tenant record could not be loaded: no plan "
                    + "upgrade was applied and no receipt was issued. A pending upgrade stays pending and can be "
                    + "retried.", event.getInvoiceId(), tenantId, ex);
            return;
        }
        if (tenant == null) {
            log.error("Invoice '{}' was paid for unknown tenant '{}': nothing was applied or issued.",
                    event.getInvoiceId(), tenantId);
            return;
        }
        try {
            TenantContextTemplate.call(tenant, () -> SystemPermissionContext.callAsSystem(
                    () -> inNewTransaction(() -> apply(event))));
        } catch (RuntimeException ex) {
            // The payment is not undone by this: the invoice stays paid and whatever is still
            // pending stays visible as pending.
            log.error("Invoice '{}' of tenant '{}' was paid, but applying it failed. A pending upgrade stays "
                    + "pending and can be retried; no receipt was issued for it.", event.getInvoiceId(), tenantId,
                    ex);
        }
    }

    private Void apply(InvoicePaidEvent event) {
        String tenantId = event.getTenantId();
        Optional<Invoice> invoice = invoiceHelper.findById(event.getInvoiceId());
        if (invoice.isEmpty()) {
            log.warn("Invoice '{}' of tenant '{}' was reported paid but no such invoice exists; nothing applied.",
                    event.getInvoiceId(), tenantId);
            return null;
        }
        if (!invoice.get().tenantId().equals(tenantId)) {
            log.error("Invoice '{}' belongs to another tenant than '{}'; refusing to apply it.",
                    event.getInvoiceId(), tenantId);
            return null;
        }

        Optional<PlanUpgrade> applied = checkoutService.applyPending(tenantId, event.getInvoiceId());
        if (applied.isPresent()) {
            // The receipt names the upgrade only when the upgrade actually happened.
            receiptService.issue(tenantId, invoice.get(), event.getPaidAt(), providerId(event),
                    event.getProviderChargeRef(), "Plan upgrade from " + applied.get().fromPlan() + " to "
                            + applied.get().toPlan() + " (invoice " + event.getInvoiceId() + ")");
            return null;
        }
        PaymentReceipt receipt = receiptService.issue(tenantId, invoice.get(), event.getPaidAt(),
                providerId(event), event.getProviderChargeRef(), "Invoice " + event.getInvoiceId());
        log.debug("Invoice '{}' of tenant '{}' settled; receipt '{}' issued", event.getInvoiceId(), tenantId,
                receipt.receiptId());
        return null;
    }

    /**
     * The gateway that settled the invoice. A charge reference only exists when a gateway made
     * the charge, and the provider is then the one on the tenant's own payment profile - read,
     * never assumed. A zero-amount invoice or a webhook that carries no charge reference leaves
     * both fields null rather than naming a provider that did not charge anything.
     */
    private String providerId(InvoicePaidEvent event) {
        if (event.getProviderChargeRef() == null || event.getProviderChargeRef().isBlank()) {
            return null;
        }
        try {
            return profileHelper.findByTenantId(event.getTenantId()).map(profile -> profile.providerId())
                    .orElse(null);
        } catch (RuntimeException ex) {
            log.debug("Could not read the payment profile of tenant '{}': {}", event.getTenantId(), ex.getMessage());
            return null;
        }
    }

    private <T> T inNewTransaction(Supplier<T> action) {
        if (requiresNew == null) {
            return action.get();
        }
        return requiresNew.execute(status -> action.get());
    }
}

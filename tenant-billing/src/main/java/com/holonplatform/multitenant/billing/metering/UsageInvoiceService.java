package com.holonplatform.multitenant.billing.metering;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.billing.Invoice;
import com.holonplatform.multitenant.billing.InvoiceLineItem;
import com.holonplatform.multitenant.billing.InvoiceStatus;
import com.holonplatform.multitenant.billing.TenantBillingException;
import com.holonplatform.multitenant.billing.TenantBillingService;
import com.holonplatform.multitenant.billing.UsageRecord;
import com.holonplatform.multitenant.billing.invoicing.InvoiceNumberGenerator;
import com.holonplatform.multitenant.billing.internal.InvoiceDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.InvoiceLineItemDatastoreHelper;
import com.holonplatform.multitenant.billing.internal.UsageRecordDatastoreHelper;
import com.holonplatform.multitenant.billing.pricing.UsagePrice;
import com.holonplatform.multitenant.billing.pricing.UsagePriceProvider;
import com.holonplatform.multitenant.billing.tax.TaxAmount;
import com.holonplatform.multitenant.billing.tax.TaxCalculator;
import com.holonplatform.multitenant.billing.tax.TaxRule;
import com.holonplatform.multitenant.permissions.annotation.RequiresPermission;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Aggregates recorded usage for a billing period into persisted invoice line items and one
 * invoice.
 *
 * <h2>Invariants</h2>
 * <ul>
 *   <li><b>Idempotent per period.</b> The invoice's {@code externalRef} encodes the tenant and
 *       period; a second call returns the existing invoice without allocating another number,
 *       inserting more lines or re-marking usage.</li>
 *   <li><b>No unpriced or mixed-currency money.</b> Every metric needs a price from
 *       {@link UsagePriceProvider}; a missing price or two currencies in one invoice fails the
 *       whole run before anything is written.</li>
 *   <li><b>Explicit rounding.</b> Line amounts and taxes are rounded with the constructor's
 *       {@code RoundingMode} to two decimals. A {@link TaxRule} is optional: when none is
 *       configured no tax is added (the application opted out) — no rate is invented.</li>
 *   <li><b>Atomic marking.</b> Usage records are flipped from RECORDED to INVOICED with a
 *       guarded bulk update; if fewer rows change than were aggregated, billing rolls back so
 *       the same usage can never be invoiced twice.</li>
 * </ul>
 *
 * <h2>Authorization</h2>
 * <p>Issuing an invoice ({@link #issueInvoice}) is a billing write and carries
 * {@code @RequiresPermission({"BILLING_MANAGE", "ADMIN"})}. The scheduled
 * {@code UsageReconciliationJob} has no human principal and runs its per-tenant work inside
 * {@link com.holonplatform.multitenant.permissions.SystemPermissionContext}.</p>
 */
public class UsageInvoiceService {

    private static final Logger log = LoggerFactory.getLogger(UsageInvoiceService.class);

    private static final int PAGE_SIZE = 500;
    private static final int MONEY_SCALE = 2;

    private final UsageRecordDatastoreHelper usageHelper;
    private final InvoiceLineItemDatastoreHelper lineItemHelper;
    private final InvoiceDatastoreHelper invoiceHelper;
    private final TenantBillingService billingService;
    private final InvoiceNumberGenerator invoiceNumberGenerator;
    /** Null when no usage pricing is configured — invoicing fails closed. */
    private final UsagePriceProvider priceProvider;
    private final TaxCalculator taxCalculator;
    /** Null means "no tax configured"; the caller opted out explicitly by not configuring a rule. */
    private final TaxRule taxRule;
    private final RoundingMode roundingMode;
    private final TransactionTemplate transactionTemplate;

    public UsageInvoiceService(UsageRecordDatastoreHelper usageHelper,
            InvoiceLineItemDatastoreHelper lineItemHelper, InvoiceDatastoreHelper invoiceHelper,
            TenantBillingService billingService, InvoiceNumberGenerator invoiceNumberGenerator,
            UsagePriceProvider priceProvider, TaxCalculator taxCalculator, TaxRule taxRule,
            RoundingMode roundingMode, TransactionTemplate transactionTemplate) {
        this.usageHelper = Objects.requireNonNull(usageHelper, "usageHelper must not be null");
        this.lineItemHelper = Objects.requireNonNull(lineItemHelper, "lineItemHelper must not be null");
        this.invoiceHelper = Objects.requireNonNull(invoiceHelper, "invoiceHelper must not be null");
        this.billingService = Objects.requireNonNull(billingService, "billingService must not be null");
        this.invoiceNumberGenerator = Objects.requireNonNull(invoiceNumberGenerator,
                "invoiceNumberGenerator must not be null");
        this.priceProvider = priceProvider;
        this.taxCalculator = Objects.requireNonNull(taxCalculator, "taxCalculator must not be null");
        this.taxRule = taxRule;
        this.roundingMode = Objects.requireNonNull(roundingMode, "roundingMode must not be null");
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * Issues one usage invoice for the half-open period {@code [periodStart, periodEnd)}.
     *
     * @param tenantId    tenant; must not be null
     * @param periodStart inclusive start; must not be null
     * @param periodEnd   exclusive end; must not be null and after {@code periodStart}
     * @return the new or existing invoice, or empty when there was no recorded usage to bill
     * @throws TenantBillingException if pricing is missing, currencies are mixed, or concurrent
     *                               billing was detected
     */
    @RequiresPermission({"BILLING_MANAGE", "ADMIN"})
    public Optional<Invoice> issueInvoice(String tenantId, Instant periodStart, Instant periodEnd) {
        requireTenant(tenantId);
        Objects.requireNonNull(periodStart, "periodStart must not be null");
        Objects.requireNonNull(periodEnd, "periodEnd must not be null");
        if (!periodEnd.isAfter(periodStart)) {
            throw new IllegalArgumentException("periodEnd must be after periodStart");
        }
        return inTransaction(() -> issueInternal(tenantId, periodStart, periodEnd));
    }

    private Optional<Invoice> issueInternal(String tenantId, Instant periodStart, Instant periodEnd) {
        String externalRef = "usage:" + tenantId + ":" + periodStart.toEpochMilli() + ":"
                + periodEnd.toEpochMilli();
        Optional<Invoice> existing = invoiceHelper.findByExternalRef(externalRef);
        if (existing.isPresent()) {
            log.debug("Usage invoice for tenant '{}' and period already exists: '{}'",
                    tenantId, existing.get().invoiceId());
            return existing;
        }

        Map<String, BigDecimal> quantitiesByMetric = new TreeMap<>();
        long aggregatedRecords = 0L;
        int offset = 0;
        while (true) {
            List<UsageRecord> page = usageHelper.findRecordedByRange(tenantId, periodStart, periodEnd,
                    offset, PAGE_SIZE);
            if (page.isEmpty()) {
                break;
            }
            for (UsageRecord record : page) {
                quantitiesByMetric.merge(record.metric(), record.quantity(), BigDecimal::add);
            }
            aggregatedRecords += page.size();
            offset += page.size();
            if (page.size() < PAGE_SIZE) {
                break;
            }
        }
        if (quantitiesByMetric.isEmpty()) {
            return Optional.empty();
        }
        if (priceProvider == null) {
            throw new TenantBillingException(tenantId,
                    "No UsagePriceProvider configured; refusing to invoice usage without prices");
        }

        List<PendingLine> pendingLines = new ArrayList<>();
        String currency = null;
        BigDecimal total = BigDecimal.ZERO.setScale(MONEY_SCALE, roundingMode);
        for (Map.Entry<String, BigDecimal> entry : quantitiesByMetric.entrySet()) {
            String metric = entry.getKey();
            BigDecimal quantity = entry.getValue();
            UsagePrice price = priceProvider.priceFor(tenantId, metric)
                    .orElseThrow(() -> new TenantBillingException(tenantId,
                            "No price configured for usage metric '" + metric
                                    + "'; refusing to guess a price"));
            if (currency == null) {
                currency = price.currency();
            } else if (!currency.equalsIgnoreCase(price.currency())) {
                throw new TenantBillingException(tenantId,
                        "Usage for tenant '" + tenantId + "' spans currencies " + currency + " and "
                                + price.currency() + "; refusing to issue one invoice");
            }
            BigDecimal net = quantity.multiply(price.unitPrice()).setScale(MONEY_SCALE, roundingMode);
            BigDecimal tax = BigDecimal.ZERO.setScale(MONEY_SCALE, roundingMode);
            if (taxRule != null) {
                TaxAmount taxAmount = taxCalculator.calculate(price.currency(), net, taxRule);
                tax = taxAmount.taxAmount().setScale(MONEY_SCALE, roundingMode);
            }
            String description = price.description() == null || price.description().isBlank()
                    ? metric : price.description();
            pendingLines.add(new PendingLine(metric, description, quantity, price.unitPrice(), net, tax));
            total = total.add(net).add(tax).setScale(MONEY_SCALE, roundingMode);
        }
        if (currency == null) {
            throw new TenantBillingException(tenantId, "Could not determine invoice currency from usage prices");
        }

        String invoiceId = invoiceNumberGenerator.nextInvoiceNumber(tenantId);
        Instant now = Instant.now();
        Invoice invoice = Invoice.builder(invoiceId, tenantId)
                .amountDue(total)
                .currency(currency)
                .status(InvoiceStatus.OPEN)
                .issuedAt(now)
                .externalRef(externalRef)
                .build();
        Invoice saved = billingService.saveInvoice(invoice);

        int lineNumber = 1;
        for (PendingLine line : pendingLines) {
            InvoiceLineItem item = new InvoiceLineItem(UUID.randomUUID().toString(), saved.invoiceId(),
                    tenantId, Integer.valueOf(lineNumber++), line.description(), line.metric(),
                    line.quantity(), line.unitPrice(), line.netAmount(), line.taxAmount(), currency, now);
            lineItemHelper.insert(item);
        }

        long marked = usageHelper.markInvoiced(tenantId, periodStart, periodEnd, saved.invoiceId());
        if (marked != aggregatedRecords) {
            throw new TenantBillingException(tenantId,
                    "Concurrent usage billing detected for tenant '" + tenantId + "' (aggregated "
                            + aggregatedRecords + " records but marked " + marked
                            + "); rolling back so usage is not invoiced twice");
        }
        log.info("Issued usage invoice '{}' for tenant '{}': {} line(s), amount {} {}, {} record(s)",
                saved.invoiceId(), tenantId, pendingLines.size(), total, currency, aggregatedRecords);
        return Optional.of(saved);
    }

    /** Returns the persisted line items of an invoice, in display order. */
    public List<InvoiceLineItem> findLineItems(String tenantId, String invoiceId) {
        requireTenant(tenantId);
        Objects.requireNonNull(invoiceId, "invoiceId must not be null");
        return lineItemHelper.findByInvoiceId(tenantId, invoiceId);
    }

    private static void requireTenant(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        if (tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId must not be blank");
        }
        TenantContext.requireMatchingTenant(tenantId);
    }

    private <T> T inTransaction(Supplier<T> action) {
        if (transactionTemplate == null) {
            return action.get();
        }
        return transactionTemplate.execute(status -> action.get());
    }

    private record PendingLine(String metric, String description, BigDecimal quantity,
            BigDecimal unitPrice, BigDecimal netAmount, BigDecimal taxAmount) {
    }
}

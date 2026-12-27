package com.holonplatform.multitenant.admin.console;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.core.query.QuerySort;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingRequest;
import com.holonplatform.multitenant.lifecycle.ExportFormat;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleSnapshot;
import com.holonplatform.multitenant.onboarding.ProvisioningHistoryEntry;
import com.holonplatform.multitenant.onboarding.TenantOnboardingResult;
import com.vaadin.flow.server.streams.DownloadHandler;

/**
 * Everything the tenant console screens do, in one place.
 *
 * <p>The screens never touch the registry or the platform services directly: this service
 * authorizes every call, runs it in platform scope where the registry lives, and translates the
 * framework's list contract into a query the registry can answer. That keeps "the button is
 * hidden" and "the work is refused" the same decision, and it keeps the fail-closed rules in one
 * reviewable class instead of spread over four views.
 *
 * <h2>The list contract</h2>
 * <p>{@link #fetch}, {@link #count} and {@link #positionOf} implement what
 * {@code Components.entityList(...)} asks for. They accept only a {@link TenantConsoleFilter} and
 * no sort: a Holon {@link QuerySort} cannot be read back, so a sort the console did not declare
 * could not be translated, and ignoring one would silently reorder the operator's list. Both are
 * refused with an {@link IllegalArgumentException}, and the screens declare no sortable column.
 */
public interface TenantConsoleService {

	/** The resource the console's screen permissions belong to: {@code tenants:READ}, {@code tenants:CREATE}, ... */
	String RESOURCE = "tenants";

	// ── reading the registry ─────────────────────────────────────────────────────────────

	/**
	 * One chunk of rows, in the console's order (display name, then tenant id).
	 *
	 * @throws IllegalArgumentException when the filter is not a {@link TenantConsoleFilter} or a sort is given
	 */
	Stream<TenantDetails> fetch(int offset, int limit, String text, QueryFilter filter, QuerySort sort);

	/** How many rows the filter selects, ignoring the search text (which the framework does not pass here). */
	long count(QueryFilter filter);

	/**
	 * The zero-based position of {@code item} under the given criteria, or null when unknown.
	 *
	 * @throws IllegalArgumentException when the filter is not a {@link TenantConsoleFilter} or a sort is given
	 */
	Integer positionOf(TenantDetails item, String text, QueryFilter filter, QuerySort sort);

	Optional<TenantDetails> findById(String tenantId);

	/** The first row of the console's order, for a detail route opened without an id. */
	Optional<TenantDetails> findFirst();

	long countByStatus(TenantStatus status);

	long countByPlan(TenantPlan plan);

	// ── tenants that need attention ───────────────────────────────────────────────────────

	/**
	 * One chunk of the tenants that are not operating normally - provisioning, suspended or
	 * deleted - in the console's order, each with what is known about it and the one action that
	 * applies.
	 *
	 * <p>A {@link TenantConsoleFilter} narrows the list further; anything else is refused, as in
	 * {@link #fetch}.
	 *
	 * @throws IllegalArgumentException when the filter is not a {@link TenantConsoleFilter} or a sort is given
	 * @throws IllegalStateException when this implementation has no operations list
	 */
	default Stream<TenantAttention> attention(int offset, int limit, String text, QueryFilter filter,
			QuerySort sort) {
		throw new IllegalStateException("This tenant console service does not implement the operations list");
	}

	/**
	 * How many tenants need attention under the filter.
	 *
	 * @throws IllegalStateException when this implementation has no operations list
	 */
	default long attentionCount(QueryFilter filter) {
		throw new IllegalStateException("This tenant console service does not implement the operations list");
	}

	/**
	 * The zero-based position of {@code item} in the operations list, or null when unknown.
	 *
	 * @throws IllegalStateException when this implementation has no operations list
	 */
	default Integer attentionPositionOf(TenantAttention item, String text, QueryFilter filter, QuerySort sort) {
		throw new IllegalStateException("This tenant console service does not implement the operations list");
	}

	// ── retention and tombstones ──────────────────────────────────────────────────────────

	/**
	 * One chunk of the tombstoned tenants, in the console's order, each with what its record says
	 * about the data it left behind.
	 *
	 * <p>A {@link TenantConsoleFilter} narrows the list further; anything else is refused, as in
	 * {@link #fetch}.
	 *
	 * @throws IllegalArgumentException when the filter is not a {@link TenantConsoleFilter} or a sort is given
	 * @throws IllegalStateException when this implementation has no retention list
	 */
	default Stream<TenantRetention> retention(int offset, int limit, String text, QueryFilter filter,
			QuerySort sort) {
		throw new IllegalStateException("This tenant console service does not implement the retention list");
	}

	/**
	 * How many tenants are tombstoned under the filter.
	 *
	 * @throws IllegalStateException when this implementation has no retention list
	 */
	default long retentionCount(QueryFilter filter) {
		throw new IllegalStateException("This tenant console service does not implement the retention list");
	}

	/**
	 * The zero-based position of {@code item} in the retention list, or null when unknown.
	 *
	 * @throws IllegalStateException when this implementation has no retention list
	 */
	default Integer retentionPositionOf(TenantRetention item, String text, QueryFilter filter, QuerySort sort) {
		throw new IllegalStateException("This tenant console service does not implement the retention list");
	}

	// ── scheduled jobs ───────────────────────────────────────────────────────────────────

	/**
	 * Whether this deployment records when the platform's scheduled jobs last ran.
	 *
	 * <p>False when there is no job-run store: every job still runs, and nothing about it is
	 * remembered.
	 */
	default boolean jobRunsRecorded() {
		return false;
	}

	/**
	 * One chunk of the scheduled jobs the console lists, in the console's order, each with the
	 * latest run the platform recorded for it.
	 *
	 * <p>The screen declares no filter and no sortable column, so a filter or a sort is refused
	 * rather than answered from a list that would then be lying about what it shows.
	 *
	 * @throws IllegalArgumentException when a filter or a sort is given
	 * @throws IllegalStateException when the console cannot read job runs, or the recorded runs
	 *         cannot be read - the screen says so instead of showing an empty list
	 */
	default Stream<JobRunSummary> jobRuns(int offset, int limit, String text, QueryFilter filter, QuerySort sort) {
		throw new IllegalStateException("The tenant console cannot read job runs: the platform records none");
	}

	/**
	 * How many jobs the console lists. The search text is not passed here by the framework, so this
	 * is the whole list.
	 *
	 * @throws IllegalArgumentException when a filter is given
	 * @throws IllegalStateException when the console cannot read job runs
	 */
	default long jobRunCount(QueryFilter filter) {
		throw new IllegalStateException("The tenant console cannot read job runs: the platform records none");
	}

	/**
	 * The zero-based position of {@code item} in the jobs list, or null when unknown.
	 *
	 * @throws IllegalArgumentException when a filter or a sort is given
	 * @throws IllegalStateException when the console cannot read job runs
	 */
	default Integer jobRunPositionOf(JobRunSummary item, String text, QueryFilter filter, QuerySort sort) {
		throw new IllegalStateException("The tenant console cannot read job runs: the platform records none");
	}

	// ── quotas and usage (only when tenant-quotas is present) ───────────────────────────

	/** Whether the console can read a tenant's quotas at all. */
	default boolean quotasSupported() {
		return false;
	}

	/**
	 * Every quota registered for the tenant, in key order, each with the usage the platform
	 * reported and how it compares with the limit.
	 *
	 * <p>A quota the platform cannot evaluate is reported as such rather than left out: an
	 * operator has to see the quota that is misconfigured next to the ones that are fine.
	 *
	 * @throws IllegalStateException when the console cannot read quotas
	 * @throws IllegalArgumentException when the tenant does not exist
	 */
	default List<QuotaSummary> quotas(String tenantId) {
		throw new IllegalStateException(
				"The tenant console cannot read quotas: the quota module is not available");
	}

	// ── provisioning and registry edits ──────────────────────────────────────────────────

	/**
	 * Provisions a tenant through the onboarding service. A duplicate id and a provisioning
	 * failure are reported on the result, not thrown.
	 */
	TenantOnboardingResult provision(TenantProvisioningForm form);

	/** The recorded provisioning history, oldest first. */
	List<ProvisioningHistoryEntry> provisioningHistory(String tenantId);

	/** Resumes a tenant left in {@code PROVISIONING}. */
	TenantOnboardingResult resumeProvisioning(String tenantId);

	/**
	 * Saves the editable registry fields of an existing tenant.
	 *
	 * @throws IllegalStateException when the submitted record changes the plan or the status,
	 *         which only the lifecycle actions may do
	 */
	TenantDetails update(TenantDetails tenant);

	// ── suspension ───────────────────────────────────────────────────────────────────────

	/**
	 * Suspends a tenant reversibly and records the reason on its record.
	 *
	 * @param reason why the tenant is being suspended; required
	 * @throws IllegalStateException when an offboarding workflow is already under way
	 */
	TenantDetails suspend(String tenantId, String reason);

	/**
	 * Reactivates a suspended tenant and clears the recorded suspension reason.
	 *
	 * @throws IllegalStateException when the tenant is being offboarded: an offboarding
	 *         suspension is not reversible, termination is the only way forward
	 */
	TenantDetails activate(String tenantId);

	// ── offboarding ──────────────────────────────────────────────────────────────────────

	/** Suspends the tenant for offboarding: access is blocked and the data is kept until termination. */
	TenantLifecycleSnapshot beginOffboarding(String tenantId, String reason);

	/** Begins or resumes termination; the export runs before the tenant is marked terminated. */
	TenantLifecycleSnapshot terminate(TenantOffboardingRequest request);

	/** Resumes a termination that was interrupted. */
	TenantLifecycleSnapshot resumeTermination(String tenantId);

	/** The recorded offboarding state, or empty when the tenant is operating normally. */
	Optional<TenantLifecycleSnapshot> lifecycle(String tenantId);

	/** The durable evidence of what offboarding did, oldest first. */
	List<String> evidence(String tenantId);

	/** The platform defaults a termination falls back to. */
	LifecycleDefaults lifecycleDefaults();

	/** Whether an application registered a {@link TenantConsoleExportHandler}, i.e. whether an export can be downloaded. */
	boolean exportHandOffAvailable();

	/**
	 * A downloadable resource for the export written at {@code exportPath}, when the application
	 * registered a {@link TenantConsoleExportHandler}.
	 */
	Optional<DownloadHandler> exportResource(String tenantId, ExportFormat format, Path exportPath);

	// ── plan change (only when billing is on the classpath) ───────────────────────────────

	/** Whether the console can change a tenant's plan at all. */
	boolean planChangeSupported();

	/** The tenant's subscription, or empty when billing is absent or the tenant has none. */
	Optional<SubscriptionSummary> subscription(String tenantId);

	/**
	 * What changing to {@code newPlan} would cost, computed without writing anything. Empty when
	 * there is no subscription, the subscription cannot change plan, or a price is unknown - the
	 * platform never guesses money.
	 */
	Optional<PlanChangePreview> previewPlanChange(String tenantId, TenantPlan newPlan);

	/**
	 * Changes the plan with proration.
	 *
	 * @throws IllegalStateException when the console cannot change plans
	 */
	PlanChangeOutcome changePlan(String tenantId, TenantPlan newPlan);

	// ── subscription and invoices (only when billing is on the classpath) ────────────────

	/**
	 * Whether the console can read a subscription and its invoices at all. Unlike
	 * {@link #planChangeSupported()}, this does not depend on the plan change being enabled: an
	 * application that keeps plan changes to tenant admins still gets the invoices.
	 */
	default boolean billingSupported() {
		return false;
	}

	/** One page of the tenant's invoices, newest first. Empty when billing is absent. */
	default List<InvoiceSummary> invoices(String tenantId, int offset, int limit) {
		return List.of();
	}

	/** How many invoices the tenant has; zero when billing is absent. */
	default long invoiceCount(String tenantId) {
		return 0L;
	}

	/** One invoice of one tenant, or empty when billing is absent or the tenant has no such invoice. */
	default Optional<InvoiceSummary> invoice(String tenantId, String invoiceId) {
		return Optional.empty();
	}

	/**
	 * Cancels the tenant's subscription. Access continues until the end of the paid period.
	 *
	 * @throws IllegalStateException when the console cannot change a subscription
	 */
	default SubscriptionSummary cancelSubscription(String tenantId) {
		throw new IllegalStateException("The tenant console cannot cancel a subscription: billing is not available");
	}

	// ── upgrade checkout, payment and receipts (only when billing is on the classpath) ──

	/**
	 * Whether the console can start an upgrade checkout, pay an invoice and read receipts at all.
	 */
	default boolean upgradeCheckoutSupported() {
		return false;
	}

	/**
	 * What an upgrade to {@code newPlan} would cost through the checkout, computed without writing
	 * anything. Empty when it cannot be priced; a priced change the checkout will not sell (a
	 * downgrade) comes back with {@link UpgradePreview#payable()} false and a refusal.
	 */
	default Optional<UpgradePreview> previewUpgrade(String tenantId, TenantPlan newPlan) {
		return Optional.empty();
	}

	/**
	 * Starts an upgrade checkout: raises the invoice for the prorated upgrade and records the
	 * pending upgrade. The plan is not changed until that invoice is paid.
	 *
	 * @throws IllegalStateException when the console cannot start a checkout
	 */
	default UpgradeCheckoutOutcome startUpgrade(String tenantId, TenantPlan newPlan) {
		throw new IllegalStateException("The tenant console cannot start an upgrade checkout: billing is not available");
	}

	/** The tenant's upgrade that is waiting for its invoice to be paid, if there is one. */
	default Optional<PlanUpgradeSummary> pendingUpgrade(String tenantId) {
		return Optional.empty();
	}

	/** Whether a payment gateway is configured; without one, nothing can be charged. */
	default boolean paymentGatewayConfigured() {
		return false;
	}

	/** The tenant's payment profile, or empty when it has none or billing is absent. */
	default Optional<PaymentProfileSummary> paymentProfile(String tenantId) {
		return Optional.empty();
	}

	/**
	 * Attempts to pay an invoice with the tenant's default payment method.
	 *
	 * <p>Only a verified charge settles it; every other outcome is reported as such and leaves the
	 * invoice unpaid. When it does settle, the platform applies a pending upgrade for that invoice
	 * and issues the receipt.
	 *
	 * @throws IllegalStateException when the console cannot pay an invoice
	 */
	default PaymentAttemptSummary payInvoice(String tenantId, String invoiceId) {
		throw new IllegalStateException("The tenant console cannot pay an invoice: billing is not available");
	}

	/** The receipt of a settled invoice, or empty when none was issued. */
	default Optional<PaymentReceiptSummary> paymentReceipt(String tenantId, String invoiceId) {
		return Optional.empty();
	}

	/** The lines of one invoice, in display order. Empty when billing is absent. */
	default List<InvoiceLineSummary> invoiceLines(String tenantId, String invoiceId) {
		return List.of();
	}

	/**
	 * A downloadable, printable receipt of a settled invoice.
	 *
	 * @return the download, or empty when no receipt was issued for the invoice
	 */
	default Optional<DownloadHandler> receiptDownload(String tenantId, String invoiceId) {
		return Optional.empty();
	}

	// ── payment method, refunds and dunning (only when the billing module offers them) ──

	/** Whether the console can attach a payment method and refund at all. */
	default boolean paymentOperationsSupported() {
		return false;
	}

	/**
	 * Creates the tenant's customer at the payment provider, or returns the one that already
	 * exists. A tenant needs one before a payment method can be attached.
	 *
	 * @throws IllegalStateException when the console cannot reach a payment provider
	 */
	default PaymentProfileSummary registerPaymentCustomer(String tenantId) {
		throw new IllegalStateException("The tenant console cannot register a payment customer: billing is not "
				+ "available, or no payment gateway is configured");
	}

	/**
	 * Attaches a tokenised payment method to the tenant's provider customer and makes it the
	 * default method invoices are charged to.
	 *
	 * @throws IllegalStateException when the console cannot reach a payment provider
	 */
	default PaymentProfileSummary attachPaymentMethod(String tenantId, PaymentMethodForm form) {
		throw new IllegalStateException("The tenant console cannot attach a payment method: billing is not "
				+ "available, or no payment gateway is configured");
	}

	/** Every refund of one invoice, in the order they were requested. Empty when refunds are unavailable. */
	default List<PaymentRefundSummary> invoiceRefunds(String tenantId, String invoiceId) {
		return List.of();
	}

	/**
	 * What can still be refunded for an invoice, or empty when it has no receipt, was settled
	 * without a provider charge, or refunds are unavailable.
	 */
	default Optional<BigDecimal> refundableAmount(String tenantId, String invoiceId) {
		return Optional.empty();
	}

	/**
	 * Refunds part or all of a settled invoice and records the outcome.
	 *
	 * <p>A refund returns money: it does not un-pay the invoice, does not rewrite the receipt and
	 * does not move the tenant back to an earlier plan.
	 *
	 * @param idempotencyKey identifies this request, so a retried click replays the same refund
	 *                       instead of making a second one
	 * @throws IllegalStateException when the console cannot refund
	 */
	default PaymentRefundSummary refundInvoice(String tenantId, String invoiceId, BigDecimal amount, String reason,
			String idempotencyKey) {
		throw new IllegalStateException("The tenant console cannot refund: billing is not available, or the "
				+ "billing module records no refunds");
	}

	/** Whether the console can read and advance a dunning case at all. */
	default boolean dunningSupported() {
		return false;
	}

	/** The tenant's dunning case, or empty when it has none or dunning is unavailable. */
	default Optional<DunningSummary> dunning(String tenantId) {
		return Optional.empty();
	}

	/**
	 * Processes what is due for the tenant at this instant. The platform's own schedule decides:
	 * nothing is forced, and an empty result means nothing was due.
	 *
	 * @throws IllegalStateException when the console cannot advance a dunning case
	 */
	default List<DunningSummary> processDueDunning(String tenantId) {
		throw new IllegalStateException("The tenant console cannot advance dunning: the billing module has no "
				+ "dunning service");
	}

	/**
	 * The limit every registered quota sets for {@code plan}, in key order - what a plan change
	 * would switch the tenant to. Empty when the quota module is absent.
	 */
	default List<QuotaLimitSummary> planQuotaLimits(TenantPlan plan) {
		return List.of();
	}

	// ── audit trail (only when tenant-audit is present) ──────────────────────────────────

	/** Whether the console can show a tenant's audit trail at all. */
	boolean auditSupported();

	/**
	 * One page of the tenant's audit entries, newest first. Empty when the console has no audit
	 * module, or when the tenant no longer exists.
	 */
	List<AuditEntrySummary> auditEntries(String tenantId, int offset, int limit);

	/** How many audit entries the tenant has; zero when the console has no audit module. */
	long auditEntryCount(String tenantId);

	/**
	 * The action names the audit module records, so the audit tab offers the module's own set
	 * rather than a copy of it. Empty when the console has no audit module.
	 */
	default List<String> auditActions() {
		return List.of();
	}

	/** The severity names the audit module records. Empty when the console has no audit module. */
	default List<String> auditSeverities() {
		return List.of();
	}

	/**
	 * One page of the tenant's audit entries narrowed by one filter, newest first.
	 *
	 * <p>The audit module narrows a trail by action <em>or</em> by severity, so a combination is
	 * refused rather than answered from a page whose size nobody knows.
	 *
	 * @param severity the severity to keep, or null for every severity
	 * @param action   the action to keep, or null for every action
	 * @throws IllegalArgumentException when both filters are given, or a name is not one the audit
	 *         module records
	 */
	default List<AuditEntrySummary> auditEntries(String tenantId, String severity, String action, int offset,
			int limit) {
		return List.of();
	}

	/**
	 * How many entries the filter selects, or empty when the audit module cannot count it - which
	 * is the case for an action filter. The console reports an unknown total as unknown.
	 */
	default Optional<Long> auditEntryCount(String tenantId, String severity, String action) {
		return Optional.empty();
	}

	/**
	 * Verifies the tenant's tamper-evidence chain.
	 *
	 * @throws IllegalStateException when the console has no audit module
	 */
	AuditVerificationSummary verifyAuditChain(String tenantId);

	/**
	 * A downloadable export of the whole audit trail.
	 *
	 * @param format one of the audit module's export formats; anything else is refused
	 * @return the download, or empty when the console has no audit module or the tenant is gone
	 */
	Optional<DownloadHandler> auditExport(String tenantId, String format);
}

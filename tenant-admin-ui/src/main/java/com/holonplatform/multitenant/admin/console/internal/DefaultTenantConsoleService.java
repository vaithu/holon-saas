package com.holonplatform.multitenant.admin.console.internal;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.core.query.QuerySort;
import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantContextTemplate;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.admin.console.AuditEntrySummary;
import com.holonplatform.multitenant.admin.console.AuditVerificationSummary;
import com.holonplatform.multitenant.admin.console.DunningSummary;
import com.holonplatform.multitenant.admin.console.InvoiceLineSummary;
import com.holonplatform.multitenant.admin.console.InvoiceSummary;
import com.holonplatform.multitenant.admin.console.JobRunSummary;
import com.holonplatform.multitenant.admin.console.LifecycleDefaults;
import com.holonplatform.multitenant.admin.console.PaymentAttemptSummary;
import com.holonplatform.multitenant.admin.console.PaymentMethodForm;
import com.holonplatform.multitenant.admin.console.PaymentProfileSummary;
import com.holonplatform.multitenant.admin.console.PaymentReceiptSummary;
import com.holonplatform.multitenant.admin.console.PaymentRefundSummary;
import com.holonplatform.multitenant.admin.console.PlanChangeOutcome;
import com.holonplatform.multitenant.admin.console.PlanChangePreview;
import com.holonplatform.multitenant.admin.console.PlanUpgradeSummary;
import com.holonplatform.multitenant.admin.console.QuotaLimitSummary;
import com.holonplatform.multitenant.admin.console.QuotaSummary;
import com.holonplatform.multitenant.admin.console.SubscriptionSummary;
import com.holonplatform.multitenant.admin.console.UpgradeCheckoutOutcome;
import com.holonplatform.multitenant.admin.console.UpgradePreview;
import com.holonplatform.multitenant.admin.console.TenantAttention;
import com.holonplatform.multitenant.admin.console.TenantConsoleAuthorizer;
import com.holonplatform.multitenant.admin.console.TenantRetention;
import com.holonplatform.multitenant.admin.console.TenantConsoleExportHandler;
import com.holonplatform.multitenant.admin.console.TenantConsoleFilter;
import com.holonplatform.multitenant.admin.console.TenantConsoleService;
import com.holonplatform.multitenant.admin.console.TenantProvisioningForm;
import com.holonplatform.multitenant.admin.console.TenantSuspensionAttributes;
import com.holonplatform.multitenant.admin.lifecycle.TenantLifecycleProperties;
import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingRequest;
import com.holonplatform.multitenant.admin.lifecycle.TenantOffboardingService;
import com.holonplatform.multitenant.admin.service.TenantAdminService;
import com.holonplatform.multitenant.job.JobRunRecorder;
import com.holonplatform.multitenant.job.JobRunState;
import com.holonplatform.multitenant.lifecycle.ExportFormat;
import com.holonplatform.multitenant.lifecycle.OffboardingState;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleAttributes;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleSnapshot;
import com.holonplatform.multitenant.onboarding.ProvisioningHistoryEntry;
import com.holonplatform.multitenant.onboarding.TenantOnboardingRequest;
import com.holonplatform.multitenant.onboarding.TenantOnboardingResult;
import com.holonplatform.multitenant.onboarding.TenantOnboardingService;
import com.vaadin.flow.server.streams.DownloadHandler;
import com.vaadin.flow.server.streams.DownloadResponse;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The console service over the platform's own services and the tenant registry.
 *
 * <h2>Translate, do not re-plumb</h2>
 * <p>{@code TenantDetails} stays on its Spring Data repository - the entity is deliberately not
 * read through Holon's reflective datastore helper, see {@code TenantDetailsRepository}. What this
 * class adds is the list contract the framework asks for ({@code fetch}, {@code count},
 * {@code positionOf}) expressed as registry queries, plus the authorization and the platform scope
 * every console call needs.
 *
 * <h2>Closed filters, no sorts</h2>
 * <p>Only {@link TenantConsoleFilter} is translated, and a sort is refused: a Holon
 * {@link QuerySort} exposes no getters, so the property and direction behind a sort the console
 * did not declare cannot be read - and a sort that is ignored is a list that lies about its order.
 * The registry is therefore always read in one declared order (display name, then tenant id), and
 * the screens declare no sortable column.
 *
 * <h2>Who authorizes</h2>
 * <p>Every method asks the {@link TenantConsoleAuthorizer} first. The platform services ask their
 * own authorizer again; that is intentional, not redundant - an application may replace the
 * console authorizer without replacing the platform one.
 */
public class DefaultTenantConsoleService implements TenantConsoleService {

	private static final Logger log = LoggerFactory.getLogger(DefaultTenantConsoleService.class);

	/** Operation names handed to the authorizer. They are also what the access policy derives from a permission. */
	static final String READ = "console.read";
	static final String CREATE = "console.create";
	static final String UPDATE = "console.update";
	static final String SUSPEND = "console.suspend";
	static final String ACTIVATE = "console.activate";
	static final String OFFBOARD = "console.offboard";
	static final String TERMINATE = "console.terminate";
	static final String RESUME = "console.resume";
	static final String EXPORT = "console.export";
	static final String PLAN_CHANGE = "console.planchange";
	static final String BILLING = "console.billing";
	static final String CANCEL_SUBSCRIPTION = "console.cancel-subscription";
	static final String UPGRADE = "console.upgrade";
	static final String PAY = "console.pay";
	static final String PAYMENT_METHOD = "console.payment-method";
	static final String REFUND = "console.refund";
	static final String DUNNING = "console.dunning";
	static final String AUDIT = "console.audit";

	/** What the operations list shows: every tenant that is not operating normally. */
	private static final List<TenantStatus> ATTENTION_STATUSES = List.of(TenantStatus.PROVISIONING,
			TenantStatus.SUSPENDED, TenantStatus.DELETED);

	private static final String SELECT = "select t from tenantdetails t";
	private static final String COUNT = "select count(t) from tenantdetails t";
	/** What an operator reads as the tenant's name: the display name, falling back to the id. */
	private static final String DISPLAY = "case when t.name is null or t.name = '' then t.tenantId else t.name end";
	private static final String ORDER = " order by " + DISPLAY + " asc, t.tenantId asc";

	private final EntityManager entityManager;
	private final TenantAdminService adminService;
	private final TenantOnboardingService onboardingService;
	private final TenantOffboardingService offboardingService;
	private final TenantLifecycleProperties lifecycleProperties;
	private final TenantConsoleAuthorizer authorizer;
	/** Null when the application registered no export hand-off. */
	private final TenantConsoleExportHandler exportHandler;
	/** Null when billing is absent or plan changes are switched off. */
	private final PlanChangeSupport planChange;
	/** Null when the audit module is absent. */
	private final AuditSupport audit;
	/** Null when billing is absent. */
	private final BillingSupport billing;
	/** Null when the quota module is absent. */
	private final QuotaSupport quota;
	/** Null when billing is absent, or the billing module has no checkout and receipt services. */
	private final UpgradeCheckoutSupport checkout;
	/** Null when the billing module records no refunds or has no payment collection service. */
	private final PaymentOperationsSupport payments;
	/** Null when the billing module has no dunning service. */
	private final DunningSupport dunningSupport;
	/** Where the platform records when its scheduled jobs last ran; the no-op recorder when it records nothing. */
	private final JobRunRecorder jobRunRecorder;

	public DefaultTenantConsoleService(EntityManager entityManager, TenantAdminService adminService,
			TenantOnboardingService onboardingService, TenantOffboardingService offboardingService,
			TenantLifecycleProperties lifecycleProperties, TenantConsoleAuthorizer authorizer,
			TenantConsoleExportHandler exportHandler, PlanChangeSupport planChange, AuditSupport audit,
			BillingSupport billing, QuotaSupport quota) {
		this(entityManager, adminService, onboardingService, offboardingService, lifecycleProperties, authorizer,
				exportHandler, planChange, audit, billing, quota, JobRunRecorder.noop());
	}

	public DefaultTenantConsoleService(EntityManager entityManager, TenantAdminService adminService,
			TenantOnboardingService onboardingService, TenantOffboardingService offboardingService,
			TenantLifecycleProperties lifecycleProperties, TenantConsoleAuthorizer authorizer,
			TenantConsoleExportHandler exportHandler, PlanChangeSupport planChange, AuditSupport audit,
			BillingSupport billing, QuotaSupport quota, JobRunRecorder jobRunRecorder) {
		this(entityManager, adminService, onboardingService, offboardingService, lifecycleProperties, authorizer,
				exportHandler, planChange, audit, billing, quota, jobRunRecorder, null);
	}

	/**
	 * The console service with the upgrade checkout port.
	 *
	 * <p>Additive constructor: the earlier ones delegate here with no checkout, so an application
	 * or a test that built the service before the checkout existed keeps working and simply gets
	 * {@link #upgradeCheckoutSupported()} false.
	 */
	public DefaultTenantConsoleService(EntityManager entityManager, TenantAdminService adminService,
			TenantOnboardingService onboardingService, TenantOffboardingService offboardingService,
			TenantLifecycleProperties lifecycleProperties, TenantConsoleAuthorizer authorizer,
			TenantConsoleExportHandler exportHandler, PlanChangeSupport planChange, AuditSupport audit,
			BillingSupport billing, QuotaSupport quota, JobRunRecorder jobRunRecorder,
			UpgradeCheckoutSupport checkout) {
		this(entityManager, adminService, onboardingService, offboardingService, lifecycleProperties, authorizer,
				exportHandler, planChange, audit, billing, quota, jobRunRecorder, checkout, null, null);
	}

	/**
	 * The console service with every optional port.
	 *
	 * <p>Additive constructor: the earlier ones delegate here without the payment-operations and
	 * dunning ports, so an application or a test that built the service before they existed keeps
	 * working and simply gets {@link #paymentOperationsSupported()} and
	 * {@link #dunningSupported()} false.
	 */
	public DefaultTenantConsoleService(EntityManager entityManager, TenantAdminService adminService,
			TenantOnboardingService onboardingService, TenantOffboardingService offboardingService,
			TenantLifecycleProperties lifecycleProperties, TenantConsoleAuthorizer authorizer,
			TenantConsoleExportHandler exportHandler, PlanChangeSupport planChange, AuditSupport audit,
			BillingSupport billing, QuotaSupport quota, JobRunRecorder jobRunRecorder,
			UpgradeCheckoutSupport checkout, PaymentOperationsSupport payments, DunningSupport dunningSupport) {
		this.jobRunRecorder = Objects.requireNonNull(jobRunRecorder, "jobRunRecorder must not be null");
		this.checkout = checkout;
		this.payments = payments;
		this.dunningSupport = dunningSupport;
		this.entityManager = Objects.requireNonNull(entityManager, "entityManager must not be null");
		this.adminService = Objects.requireNonNull(adminService, "adminService must not be null");
		this.onboardingService = Objects.requireNonNull(onboardingService, "onboardingService must not be null");
		this.offboardingService = Objects.requireNonNull(offboardingService, "offboardingService must not be null");
		this.lifecycleProperties = Objects.requireNonNull(lifecycleProperties,
				"lifecycleProperties must not be null");
		this.authorizer = Objects.requireNonNull(authorizer, "authorizer must not be null");
		this.exportHandler = exportHandler;
		this.planChange = planChange;
		this.audit = audit;
		this.billing = billing;
		this.quota = quota;
	}

	// ── reading the registry ─────────────────────────────────────────────────────────────

	@Override
	public Stream<TenantDetails> fetch(int offset, int limit, String text, QueryFilter filter, QuerySort sort) {
		authorizer.authorize(READ);
		rejectSort(sort);
		if (offset < 0) {
			throw new IllegalArgumentException("offset must not be negative");
		}
		if (limit <= 0) {
			throw new IllegalArgumentException("limit must be greater than zero");
		}
		Criteria criteria = criteria(text, filter);
		return platform(() -> {
			TypedQuery<TenantDetails> query = entityManager.createQuery(SELECT + criteria.where() + ORDER,
					TenantDetails.class);
			criteria.apply(query);
			// The rows are materialised inside the scope, so the stream the caller consumes holds
			// detached instances and no database access escapes the platform scope.
			return query.setFirstResult(offset).setMaxResults(limit).getResultList().stream();
		});
	}

	@Override
	public long count(QueryFilter filter) {
		authorizer.authorize(READ);
		Criteria criteria = criteria(null, filter);
		return platform(() -> {
			TypedQuery<Long> query = entityManager.createQuery(COUNT + criteria.where(), Long.class);
			criteria.apply(query);
			return query.getSingleResult();
		});
	}

	@Override
	public Integer positionOf(TenantDetails item, String text, QueryFilter filter, QuerySort sort) {
		authorizer.authorize(READ);
		rejectSort(sort);
		if (item == null) {
			return null;
		}
		Criteria criteria = criteria(text, filter);
		// "Strictly before this row in the console's order": fewer rows than the row itself, and
		// the tenant id breaks the tie between two tenants with the same display name.
		String before = "(" + DISPLAY + " < :display or (" + DISPLAY + " = :display and t.tenantId < :tenantId))";
		long position = platform(() -> {
			TypedQuery<Long> query = entityManager.createQuery(COUNT + criteria.where() + criteria.and(before),
					Long.class);
			criteria.apply(query);
			query.setParameter("display", displayOf(item));
			query.setParameter("tenantId", item.getTenantId());
			return query.getSingleResult();
		});
		return position > Integer.MAX_VALUE ? null : (int) position;
	}

	@Override
	public Optional<TenantDetails> findById(String tenantId) {
		authorizer.authorize(READ);
		return adminService.findById(tenantId);
	}

	@Override
	public Optional<TenantDetails> findFirst() {
		authorizer.authorize(READ);
		return platform(() -> entityManager.createQuery(SELECT + ORDER, TenantDetails.class)
				.setMaxResults(1)
				.getResultList()
				.stream()
				.findFirst());
	}

	@Override
	public long countByStatus(TenantStatus status) {
		authorizer.authorize(READ);
		return adminService.countByStatus(status);
	}

	@Override
	public long countByPlan(TenantPlan plan) {
		authorizer.authorize(READ);
		return adminService.countByPlan(plan);
	}

	// ── tenants that need attention ───────────────────────────────────────────────────────

	@Override
	public Stream<TenantAttention> attention(int offset, int limit, String text, QueryFilter filter, QuerySort sort) {
		authorizer.authorize(READ);
		rejectSort(sort);
		if (offset < 0) {
			throw new IllegalArgumentException("offset must not be negative");
		}
		if (limit <= 0) {
			throw new IllegalArgumentException("limit must be greater than zero");
		}
		Criteria criteria = attentionCriteria(text, filter);
		return platform(() -> {
			TypedQuery<TenantDetails> query = entityManager.createQuery(SELECT + criteria.where() + ORDER,
					TenantDetails.class);
			criteria.apply(query);
			// The projection reads the row's own attributes, so it is built inside the scope with
			// the row still attached: no database access escapes the platform scope.
			return query.setFirstResult(offset).setMaxResults(limit).getResultList().stream().map(TenantAttention::of);
		});
	}

	@Override
	public long attentionCount(QueryFilter filter) {
		authorizer.authorize(READ);
		Criteria criteria = attentionCriteria(null, filter);
		return platform(() -> {
			TypedQuery<Long> query = entityManager.createQuery(COUNT + criteria.where(), Long.class);
			criteria.apply(query);
			return query.getSingleResult();
		});
	}

	@Override
	public Integer attentionPositionOf(TenantAttention item, String text, QueryFilter filter, QuerySort sort) {
		authorizer.authorize(READ);
		rejectSort(sort);
		if (item == null) {
			return null;
		}
		Criteria criteria = attentionCriteria(text, filter);
		String before = "(" + DISPLAY + " < :display or (" + DISPLAY + " = :display and t.tenantId < :tenantId))";
		long position = platform(() -> {
			TypedQuery<Long> query = entityManager.createQuery(COUNT + criteria.where() + criteria.and(before),
					Long.class);
			criteria.apply(query);
			query.setParameter("display", item.getTenant());
			query.setParameter("tenantId", item.getTenantId());
			return query.getSingleResult();
		});
		return position > Integer.MAX_VALUE ? null : (int) position;
	}

	/**
	 * The list criteria plus the one condition that defines the operations list: a tenant that is
	 * not operating normally. A status chip the screen declares narrows it further; a filter that
	 * asks for an operating tenant simply selects nothing, which is the honest answer.
	 */
	private static Criteria attentionCriteria(String text, QueryFilter filter) {
		Criteria criteria = criteria(text, filter);
		criteria.conditions().add("t.status in :attention");
		criteria.parameters().put("attention", ATTENTION_STATUSES);
		return criteria;
	}

	// ── retention and tombstones ──────────────────────────────────────────────────────────

	@Override
	public Stream<TenantRetention> retention(int offset, int limit, String text, QueryFilter filter, QuerySort sort) {
		authorizer.authorize(READ);
		rejectSort(sort);
		if (offset < 0) {
			throw new IllegalArgumentException("offset must not be negative");
		}
		if (limit <= 0) {
			throw new IllegalArgumentException("limit must be greater than zero");
		}
		Criteria criteria = retentionCriteria(text, filter);
		return platform(() -> {
			TypedQuery<TenantDetails> query = entityManager.createQuery(SELECT + criteria.where() + ORDER,
					TenantDetails.class);
			criteria.apply(query);
			// The projection reads the row's own attributes, so it is built inside the scope with
			// the row still attached: no database access escapes the platform scope.
			return query.setFirstResult(offset).setMaxResults(limit).getResultList().stream().map(TenantRetention::of);
		});
	}

	@Override
	public long retentionCount(QueryFilter filter) {
		authorizer.authorize(READ);
		Criteria criteria = retentionCriteria(null, filter);
		return platform(() -> {
			TypedQuery<Long> query = entityManager.createQuery(COUNT + criteria.where(), Long.class);
			criteria.apply(query);
			return query.getSingleResult();
		});
	}

	@Override
	public Integer retentionPositionOf(TenantRetention item, String text, QueryFilter filter, QuerySort sort) {
		authorizer.authorize(READ);
		rejectSort(sort);
		if (item == null) {
			return null;
		}
		Criteria criteria = retentionCriteria(text, filter);
		String before = "(" + DISPLAY + " < :display or (" + DISPLAY + " = :display and t.tenantId < :tenantId))";
		long position = platform(() -> {
			TypedQuery<Long> query = entityManager.createQuery(COUNT + criteria.where() + criteria.and(before),
					Long.class);
			criteria.apply(query);
			query.setParameter("display", item.getTenant());
			query.setParameter("tenantId", item.getTenantId());
			return query.getSingleResult();
		});
		return position > Integer.MAX_VALUE ? null : (int) position;
	}

	/**
	 * The list criteria plus the one condition that defines the retention list: the tenant record
	 * is marked as a tombstone. The marker is written by the offboarding service together with the
	 * terminated state and survives the scrub of the tenant's own fields, so it is what says "this
	 * id is gone and its data is on a clock".
	 */
	private static Criteria retentionCriteria(String text, QueryFilter filter) {
		Criteria criteria = criteria(text, filter);
		criteria.conditions().add("exists (select 1 from tenantdetails t2 join t2.attributes a"
				+ " where t2.tenantId = t.tenantId and key(a) = :tombstoneKey and lower(value(a)) = 'true')");
		criteria.parameters().put("tombstoneKey", TenantLifecycleAttributes.TOMBSTONE);
		return criteria;
	}

	// ── scheduled jobs ───────────────────────────────────────────────────────────────────

	@Override
	public boolean jobRunsRecorded() {
		authorizer.authorize(READ);
		return jobRunRecorder.isPersistent();
	}

	@Override
	public Stream<JobRunSummary> jobRuns(int offset, int limit, String text, QueryFilter filter, QuerySort sort) {
		authorizer.authorize(READ);
		rejectSort(sort);
		rejectFilter(filter);
		if (offset < 0) {
			throw new IllegalArgumentException("offset must not be negative");
		}
		if (limit <= 0) {
			throw new IllegalArgumentException("limit must be greater than zero");
		}
		List<JobRunSummary> rows = jobRows(text);
		return (offset >= rows.size() ? List.<JobRunSummary>of()
				: rows.subList(offset, Math.min(rows.size(), offset + limit))).stream();
	}

	@Override
	public long jobRunCount(QueryFilter filter) {
		authorizer.authorize(READ);
		rejectFilter(filter);
		return jobRows(null).size();
	}

	@Override
	public Integer jobRunPositionOf(JobRunSummary item, String text, QueryFilter filter, QuerySort sort) {
		authorizer.authorize(READ);
		rejectSort(sort);
		rejectFilter(filter);
		if (item == null) {
			return null;
		}
		// The rows are rebuilt on every read, so a position is found by the job's stable name rather
		// than by identity: the row the screen holds is not the instance this read builds.
		List<JobRunSummary> rows = jobRows(text);
		for (int index = 0; index < rows.size(); index++) {
			if (rows.get(index).getJobName().equals(item.getJobName())) {
				return index;
			}
		}
		return null;
	}

	/**
	 * The rows of the jobs screen: the console's own list of jobs, each with the latest run the
	 * platform recorded. Reading is honest: a recorder that cannot be read throws, so the screen
	 * says that the runs could not be read instead of showing an empty list that means "nothing ran".
	 */
	private List<JobRunSummary> jobRows(String text) {
		List<JobRunState> recorded;
		try {
			recorded = jobRunRecorder.latestRuns();
		} catch (RuntimeException e) {
			String reason = e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName()
					: e.getMessage();
			throw new IllegalStateException("The recorded job runs could not be read: " + reason, e);
		}
		List<JobRunSummary> rows = JobCatalogue.rows(recorded, jobRunRecorder.isPersistent());
		if (text == null || text.isBlank()) {
			return rows;
		}
		// A search narrows the list and never widens it: a row is kept only when the text is in it.
		String term = text.trim().toLowerCase(Locale.ROOT);
		return rows.stream().filter(row -> matches(row, term)).toList();
	}

	private static boolean matches(JobRunSummary row, String term) {
		return contains(row.getJob(), term) || contains(row.getJobName(), term) || contains(row.getWhat(), term)
				|| contains(row.getDetail(), term) || contains(row.getState().name(), term);
	}

	private static boolean contains(String value, String term) {
		return value != null && value.toLowerCase(Locale.ROOT).contains(term);
	}

	/**
	 * The jobs screen declares no filter, so there is nothing a filter could be translated into:
	 * answering it from the unfiltered list would show rows the filter did not select.
	 */
	private static void rejectFilter(QueryFilter filter) {
		if (filter != null) {
			throw new IllegalArgumentException("The tenant console does not filter job runs: the screen declares no "
					+ "filter, so a filter cannot be honoured: " + filter);
		}
	}

	// ── provisioning and registry edits ──────────────────────────────────────────────────

	@Override
	public TenantOnboardingResult provision(TenantProvisioningForm form) {
		authorizer.authorize(CREATE);
		Objects.requireNonNull(form, "form must not be null");
		TenantOnboardingRequest request = TenantOnboardingRequest
				.builder(requireText(form.getTenantId(), "A tenant ID is required"))
				.name(trimToNull(form.getName()))
				.plan(Objects.requireNonNull(form.getPlan(), "A plan is required"))
				.adminEmail(trimToNull(form.getAdminEmail()))
				.locale(trimToNull(form.getLocale()))
				.timezone(trimToNull(form.getTimezone()))
				.build();
		return onboardingService.onboard(request);
	}

	@Override
	public List<ProvisioningHistoryEntry> provisioningHistory(String tenantId) {
		authorizer.authorize(READ);
		return onboardingService.provisioningHistory(tenantId);
	}

	@Override
	public TenantOnboardingResult resumeProvisioning(String tenantId) {
		authorizer.authorize(CREATE);
		return onboardingService.resumeProvisioning(tenantId);
	}

	@Override
	public TenantDetails update(TenantDetails tenant) {
		authorizer.authorize(UPDATE);
		Objects.requireNonNull(tenant, "tenant must not be null");
		TenantDetails stored = adminService.findById(tenant.getTenantId())
				.orElseThrow(() -> new IllegalArgumentException("Tenant not found: " + tenant.getTenantId()));
		// The plan and the status are lifecycle state: they change through suspend, activate,
		// change plan and terminate, each of which also publishes the events and invalidates the
		// caches that keep the rest of the platform in step. An edit form must never write them.
		if (stored.getPlan() != tenant.getPlan() || stored.getStatus() != tenant.getStatus()) {
			throw new IllegalStateException("The plan and the status of a tenant are changed with the lifecycle "
					+ "actions (suspend, activate, change plan, terminate), not by editing its record");
		}
		return adminService.save(tenant);
	}

	// ── suspension ───────────────────────────────────────────────────────────────────────

	@Override
	public TenantDetails suspend(String tenantId, String reason) {
		authorizer.authorize(SUSPEND);
		String text = requireText(reason, "A reason is required to suspend a tenant");
		requireNoOffboarding(tenantId, "suspended again");
		TenantDetails suspended = adminService.suspend(tenantId);
		TenantDetails marked = suspended.toBuilder()
				.attribute(TenantSuspensionAttributes.REASON, text)
				.attribute(TenantSuspensionAttributes.AT, Instant.now().toString())
				.build();
		// Two writes, not one: the status change goes through suspend(), which publishes the status
		// event and evicts the cached tenant details; the reason is then recorded next to it. If
		// the second write fails the tenant is suspended without a recorded reason, which the
		// console shows as "no reason recorded" rather than losing the suspension.
		adminService.save(marked);
		return marked;
	}

	@Override
	public TenantDetails activate(String tenantId) {
		authorizer.authorize(ACTIVATE);
		requireNoOffboarding(tenantId, "reactivated");
		TenantDetails activated = adminService.activate(tenantId);
		Map<String, String> attributes = new LinkedHashMap<>(activated.getAttributes());
		// Both keys are removed before the result is inspected: a short-circuited && would leave
		// the timestamp behind whenever the reason was there.
		boolean removedAny = attributes.remove(TenantSuspensionAttributes.REASON) != null;
		removedAny |= attributes.remove(TenantSuspensionAttributes.AT) != null;
		if (!removedAny) {
			return activated;
		}
		// The builder merges attributes, so the copy is rebuilt and the map replaced: only a
		// replacement actually takes the two keys out.
		TenantDetails withoutSuspension = activated.toBuilder().build();
		withoutSuspension.setAttributes(attributes);
		return adminService.save(withoutSuspension);
	}

	// ── offboarding ──────────────────────────────────────────────────────────────────────

	@Override
	public TenantLifecycleSnapshot beginOffboarding(String tenantId, String reason) {
		authorizer.authorize(OFFBOARD);
		return offboardingService.suspend(tenantId, requireText(reason, "A reason is required to begin offboarding"));
	}

	@Override
	public TenantLifecycleSnapshot terminate(TenantOffboardingRequest request) {
		authorizer.authorize(TERMINATE);
		Objects.requireNonNull(request, "request must not be null");
		if (request.reason() == null || request.reason().isBlank()) {
			throw new IllegalArgumentException("A reason is required to terminate a tenant");
		}
		if (exportHandler == null) {
			log.warn("Terminating tenant '{}' with no TenantConsoleExportHandler: the export is written to '{}' on "
					+ "the server and has to be collected there.", request.tenantId(),
					lifecycleProperties.getExportDirectory());
		}
		return offboardingService.terminate(request);
	}

	@Override
	public TenantLifecycleSnapshot resumeTermination(String tenantId) {
		authorizer.authorize(RESUME);
		return offboardingService.resume(tenantId);
	}

	@Override
	public Optional<TenantLifecycleSnapshot> lifecycle(String tenantId) {
		authorizer.authorize(READ);
		return offboardingService.status(tenantId);
	}

	@Override
	public List<String> evidence(String tenantId) {
		authorizer.authorize(READ);
		return offboardingService.evidence(tenantId);
	}

	@Override
	public LifecycleDefaults lifecycleDefaults() {
		authorizer.authorize(READ);
		return new LifecycleDefaults(lifecycleProperties.getDefaultRetention(),
				lifecycleProperties.getDefaultDisposition(), lifecycleProperties.getDefaultExportFormat(),
				lifecycleProperties.isExportRequired(), lifecycleProperties.getExportDirectory());
	}

	@Override
	public boolean exportHandOffAvailable() {
		return exportHandler != null;
	}

	@Override
	public Optional<DownloadHandler> exportResource(String tenantId, ExportFormat format, Path exportPath) {
		authorizer.authorize(EXPORT);
		if (exportHandler == null || exportPath == null) {
			return Optional.empty();
		}
		return exportHandler.resource(tenantId, format, exportPath);
	}

	// ── plan change ──────────────────────────────────────────────────────────────────────

	@Override
	public boolean planChangeSupported() {
		return planChange != null && planChange.available();
	}

	@Override
	public Optional<SubscriptionSummary> subscription(String tenantId) {
		authorizer.authorize(READ);
		if (planChangeSupported()) {
			return withTenant(tenantId, planChange::subscription);
		}
		// A console that may not change a plan still shows the subscription it cannot change.
		if (billingSupported()) {
			return withTenant(tenantId, billing::subscription);
		}
		return Optional.empty();
	}

	// ── subscription and invoices ────────────────────────────────────────────────────────

	@Override
	public boolean billingSupported() {
		return billing != null && billing.available();
	}

	@Override
	public List<InvoiceSummary> invoices(String tenantId, int offset, int limit) {
		authorizer.authorize(BILLING);
		if (offset < 0) {
			throw new IllegalArgumentException("offset must not be negative");
		}
		if (limit <= 0) {
			throw new IllegalArgumentException("limit must be greater than zero");
		}
		if (!billingSupported()) {
			return List.of();
		}
		return inTenant(tenantId, id -> billing.invoices(id, offset, limit)).orElse(List.of());
	}

	@Override
	public long invoiceCount(String tenantId) {
		authorizer.authorize(BILLING);
		if (!billingSupported()) {
			return 0L;
		}
		return inTenant(tenantId, billing::invoiceCount).orElse(0L);
	}

	@Override
	public Optional<InvoiceSummary> invoice(String tenantId, String invoiceId) {
		authorizer.authorize(BILLING);
		Objects.requireNonNull(invoiceId, "invoiceId must not be null");
		if (!billingSupported()) {
			return Optional.empty();
		}
		return withTenant(tenantId, id -> billing.invoice(id, invoiceId));
	}

	@Override
	public SubscriptionSummary cancelSubscription(String tenantId) {
		authorizer.authorize(CANCEL_SUBSCRIPTION);
		if (!billingSupported()) {
			throw new IllegalStateException("The tenant console cannot cancel a subscription: billing is not "
					+ "available");
		}
		return inTenant(tenantId, billing::cancel)
				.orElseThrow(() -> new IllegalArgumentException("Tenant not found: " + tenantId));
	}

	@Override
	public Optional<PlanChangePreview> previewPlanChange(String tenantId, TenantPlan newPlan) {
		authorizer.authorize(READ);
		Objects.requireNonNull(newPlan, "newPlan must not be null");
		if (!planChangeSupported()) {
			return Optional.empty();
		}
		return withTenant(tenantId, id -> planChange.preview(id, newPlan));
	}

	@Override
	public PlanChangeOutcome changePlan(String tenantId, TenantPlan newPlan) {
		authorizer.authorize(PLAN_CHANGE);
		Objects.requireNonNull(newPlan, "newPlan must not be null");
		if (!planChangeSupported()) {
			throw new IllegalStateException("The console cannot change plans: billing is not available, or "
					+ "holon.tenant.console.plan-change-enabled is false");
		}
		TenantDetails tenant = adminService.findById(tenantId)
				.orElseThrow(() -> new IllegalArgumentException("Tenant not found: " + tenantId));
		return TenantContextTemplate.call(tenant, () -> planChange.change(tenantId, newPlan));
	}

	// ── upgrade checkout, payment and receipts ───────────────────────────────────────────

	@Override
	public boolean upgradeCheckoutSupported() {
		return checkout != null && checkout.available();
	}

	@Override
	public Optional<UpgradePreview> previewUpgrade(String tenantId, TenantPlan newPlan) {
		authorizer.authorize(READ);
		Objects.requireNonNull(newPlan, "newPlan must not be null");
		if (!upgradeCheckoutSupported()) {
			return Optional.empty();
		}
		return withTenant(tenantId, id -> checkout.preview(id, newPlan));
	}

	@Override
	public UpgradeCheckoutOutcome startUpgrade(String tenantId, TenantPlan newPlan) {
		authorizer.authorize(UPGRADE);
		Objects.requireNonNull(newPlan, "newPlan must not be null");
		if (!upgradeCheckoutSupported()) {
			throw new IllegalStateException("The tenant console cannot start an upgrade checkout: billing is not "
					+ "available, or the billing module has no checkout service");
		}
		TenantDetails tenant = adminService.findById(tenantId)
				.orElseThrow(() -> new IllegalArgumentException("Tenant not found: " + tenantId));
		return TenantContextTemplate.call(tenant, () -> checkout.start(tenantId, newPlan));
	}

	@Override
	public Optional<PlanUpgradeSummary> pendingUpgrade(String tenantId) {
		authorizer.authorize(BILLING);
		if (!upgradeCheckoutSupported()) {
			return Optional.empty();
		}
		return withTenant(tenantId, checkout::pendingUpgrade);
	}

	@Override
	public boolean paymentGatewayConfigured() {
		authorizer.authorize(READ);
		return upgradeCheckoutSupported() && checkout.paymentGatewayConfigured();
	}

	@Override
	public Optional<PaymentProfileSummary> paymentProfile(String tenantId) {
		authorizer.authorize(BILLING);
		if (!upgradeCheckoutSupported()) {
			return Optional.empty();
		}
		return withTenant(tenantId, checkout::paymentProfile);
	}

	@Override
	public PaymentAttemptSummary payInvoice(String tenantId, String invoiceId) {
		authorizer.authorize(PAY);
		Objects.requireNonNull(invoiceId, "invoiceId must not be null");
		if (!upgradeCheckoutSupported()) {
			throw new IllegalStateException("The tenant console cannot pay an invoice: billing is not available, or "
					+ "the billing module has no checkout service");
		}
		return inTenant(tenantId, id -> checkout.pay(id, invoiceId))
				.orElseThrow(() -> new IllegalArgumentException("Tenant not found: " + tenantId));
	}

	@Override
	public Optional<PaymentReceiptSummary> paymentReceipt(String tenantId, String invoiceId) {
		authorizer.authorize(BILLING);
		Objects.requireNonNull(invoiceId, "invoiceId must not be null");
		if (!upgradeCheckoutSupported()) {
			return Optional.empty();
		}
		return withTenant(tenantId, id -> checkout.receipt(id, invoiceId));
	}

	@Override
	public List<InvoiceLineSummary> invoiceLines(String tenantId, String invoiceId) {
		authorizer.authorize(BILLING);
		Objects.requireNonNull(invoiceId, "invoiceId must not be null");
		if (!upgradeCheckoutSupported()) {
			return List.of();
		}
		return inTenant(tenantId, id -> checkout.invoiceLines(id, invoiceId)).orElse(List.of());
	}

	@Override
	public Optional<DownloadHandler> receiptDownload(String tenantId, String invoiceId) {
		authorizer.authorize(BILLING);
		Objects.requireNonNull(invoiceId, "invoiceId must not be null");
		if (!upgradeCheckoutSupported()) {
			return Optional.empty();
		}
		return inTenant(tenantId, id -> {
			UpgradeCheckoutSupport.ReceiptDocument document = checkout.receiptDocument(id, invoiceId);
			// The bytes are materialised inside the tenant's context; the download itself happens
			// later, on the request that serves the anchor.
			return DownloadHandler.fromInputStream(event -> new DownloadResponse(
					new ByteArrayInputStream(document.content()), document.fileName(), document.contentType(),
					document.content().length));
		});
	}

	// ── payment method, refunds and dunning ───────────────────────────────────────────────

	@Override
	public boolean paymentOperationsSupported() {
		return payments != null && payments.available();
	}

	@Override
	public PaymentProfileSummary registerPaymentCustomer(String tenantId) {
		authorizer.authorize(PAYMENT_METHOD);
		if (!paymentOperationsSupported()) {
			throw new IllegalStateException("The tenant console cannot register a payment customer: billing is not "
					+ "available, or no payment gateway is configured");
		}
		TenantDetails tenant = adminService.findById(tenantId)
				.orElseThrow(() -> new IllegalArgumentException("Tenant not found: " + tenantId));
		// The provider wants a name and an email to show a human; the registry's own values are the
		// honest ones, and both are optional there.
		return TenantContextTemplate.call(tenant, () -> payments.registerCustomer(tenantId,
				tenant.getAttributes().get("adminEmail"), tenant.getName()));
	}

	@Override
	public PaymentProfileSummary attachPaymentMethod(String tenantId, PaymentMethodForm form) {
		authorizer.authorize(PAYMENT_METHOD);
		Objects.requireNonNull(form, "form must not be null");
		if (!paymentOperationsSupported()) {
			throw new IllegalStateException("The tenant console cannot attach a payment method: billing is not "
					+ "available, or no payment gateway is configured");
		}
		return inTenant(tenantId, id -> payments.attachPaymentMethod(id, form))
				.orElseThrow(() -> new IllegalArgumentException("Tenant not found: " + tenantId));
	}

	@Override
	public List<PaymentRefundSummary> invoiceRefunds(String tenantId, String invoiceId) {
		authorizer.authorize(BILLING);
		Objects.requireNonNull(invoiceId, "invoiceId must not be null");
		if (!paymentOperationsSupported()) {
			return List.of();
		}
		return inTenant(tenantId, id -> payments.refunds(id, invoiceId)).orElse(List.of());
	}

	@Override
	public Optional<BigDecimal> refundableAmount(String tenantId, String invoiceId) {
		authorizer.authorize(BILLING);
		Objects.requireNonNull(invoiceId, "invoiceId must not be null");
		if (!paymentOperationsSupported()) {
			return Optional.empty();
		}
		return withTenant(tenantId, id -> payments.refundableAmount(id, invoiceId));
	}

	@Override
	public PaymentRefundSummary refundInvoice(String tenantId, String invoiceId, BigDecimal amount, String reason,
			String idempotencyKey) {
		authorizer.authorize(REFUND);
		Objects.requireNonNull(invoiceId, "invoiceId must not be null");
		Objects.requireNonNull(amount, "amount must not be null");
		if (!paymentOperationsSupported()) {
			throw new IllegalStateException("The tenant console cannot refund: billing is not available, or the "
					+ "billing module records no refunds");
		}
		return inTenant(tenantId, id -> payments.refund(id, invoiceId, amount, idempotencyKey, reason))
				.orElseThrow(() -> new IllegalArgumentException("Tenant not found: " + tenantId));
	}

	@Override
	public boolean dunningSupported() {
		return dunningSupport != null && dunningSupport.available();
	}

	@Override
	public Optional<DunningSummary> dunning(String tenantId) {
		authorizer.authorize(BILLING);
		if (!dunningSupported()) {
			return Optional.empty();
		}
		return withTenant(tenantId, dunningSupport::dunning);
	}

	@Override
	public List<DunningSummary> processDueDunning(String tenantId) {
		authorizer.authorize(DUNNING);
		if (!dunningSupported()) {
			throw new IllegalStateException("The tenant console cannot advance dunning: the billing module has no "
					+ "dunning service");
		}
		return inTenant(tenantId, dunningSupport::processDue).orElse(List.of());
	}

	@Override
	public List<QuotaLimitSummary> planQuotaLimits(TenantPlan plan) {
		authorizer.authorize(READ);
		Objects.requireNonNull(plan, "plan must not be null");
		if (quota == null || !quota.available()) {
			return List.of();
		}
		return quota.limits(plan);
	}

	// ── quotas and usage ─────────────────────────────────────────────────────────────────

	@Override
	public boolean quotasSupported() {
		return quota != null && quota.available();
	}

	@Override
	public List<QuotaSummary> quotas(String tenantId) {
		// Reading what a tenant uses is reading the tenant: there is no separate permission, so an
		// authorizer that answers the console's read operation keeps working unchanged.
		authorizer.authorize(READ);
		if (!quotasSupported()) {
			throw new IllegalStateException(
					"The tenant console cannot read quotas: the quota module is not available");
		}
		// Bound to the tenant, not to platform scope: a quota is evaluated against the bound
		// tenant's plan and a usage provider may read the tenant's own schema.
		return inTenant(tenantId, quota::quotas)
				.orElseThrow(() -> new IllegalArgumentException("Tenant not found: " + tenantId));
	}

	// ── audit trail ──────────────────────────────────────────────────────────────────────

	@Override
	public boolean auditSupported() {
		return audit != null && audit.available();
	}

	@Override
	public List<AuditEntrySummary> auditEntries(String tenantId, int offset, int limit) {
		authorizer.authorize(AUDIT);
		if (offset < 0) {
			throw new IllegalArgumentException("offset must not be negative");
		}
		if (limit <= 0) {
			throw new IllegalArgumentException("limit must be greater than zero");
		}
		if (!auditSupported()) {
			return List.of();
		}
		return inTenant(tenantId, id -> audit.entries(id, offset, limit)).orElse(List.of());
	}

	@Override
	public long auditEntryCount(String tenantId) {
		authorizer.authorize(AUDIT);
		if (!auditSupported()) {
			return 0L;
		}
		return inTenant(tenantId, audit::count).orElse(0L);
	}

	@Override
	public List<String> auditActions() {
		authorizer.authorize(AUDIT);
		return auditSupported() ? audit.actionNames() : List.of();
	}

	@Override
	public List<String> auditSeverities() {
		authorizer.authorize(AUDIT);
		return auditSupported() ? audit.severityNames() : List.of();
	}

	@Override
	public List<AuditEntrySummary> auditEntries(String tenantId, String severity, String action, int offset,
			int limit) {
		authorizer.authorize(AUDIT);
		if (offset < 0) {
			throw new IllegalArgumentException("offset must not be negative");
		}
		if (limit <= 0) {
			throw new IllegalArgumentException("limit must be greater than zero");
		}
		if (!auditSupported()) {
			return List.of();
		}
		return inTenant(tenantId, id -> audit.entries(id, severity, action, offset, limit)).orElse(List.of());
	}

	@Override
	public Optional<Long> auditEntryCount(String tenantId, String severity, String action) {
		authorizer.authorize(AUDIT);
		if (!auditSupported()) {
			return Optional.empty();
		}
		// withTenant rather than inTenant: the adapter already answers "unknown" with an empty
		// optional, and wrapping it again would turn a known answer into a missing one.
		return withTenant(tenantId, id -> audit.count(id, severity, action));
	}

	@Override
	public AuditVerificationSummary verifyAuditChain(String tenantId) {
		authorizer.authorize(AUDIT);
		if (!auditSupported()) {
			throw new IllegalStateException("The tenant console cannot verify an audit chain: the audit module "
					+ "is not available");
		}
		return inTenant(tenantId, audit::verify)
				.orElseThrow(() -> new IllegalArgumentException("Tenant not found: " + tenantId));
	}

	@Override
	public Optional<DownloadHandler> auditExport(String tenantId, String format) {
		authorizer.authorize(EXPORT);
		Objects.requireNonNull(format, "format must not be null");
		if (!auditSupported()) {
			return Optional.empty();
		}
		return inTenant(tenantId, id -> {
			AuditSupport.AuditExport export = audit.export(id, format);
			// The bytes are materialised once, inside the tenant's context, and the download itself
			// happens later on the request that serves the anchor.
			return DownloadHandler.fromInputStream(event -> new DownloadResponse(
					new ByteArrayInputStream(export.content()), export.fileName(), export.contentType(),
					export.content().length));
		});
	}

	// ── helpers ──────────────────────────────────────────────────────────────────────────

	/**
	 * Runs an action with the tenant bound and no platform scope, which is how tenant-scoped data
	 * (a subscription, an invoice, an audit entry) is reached: those tables live in the tenant's
	 * own schema.
	 */
	private <T> Optional<T> inTenant(String tenantId, Function<String, T> action) {
		TenantDetails tenant = adminService.findById(tenantId).orElse(null);
		if (tenant == null) {
			return Optional.empty();
		}
		return Optional.ofNullable(TenantContextTemplate.call(tenant, () -> action.apply(tenantId)));
	}

	private <T> Optional<T> withTenant(String tenantId, Function<String, Optional<T>> action) {
		return inTenant(tenantId, id -> action.apply(id).orElse(null));
	}

	private void requireNoOffboarding(String tenantId, String attempted) {
		Optional<TenantLifecycleSnapshot> lifecycle = offboardingService.status(tenantId);
		if (lifecycle.isPresent() && lifecycle.get().state() != OffboardingState.ACTIVE) {
			// An offboarding suspension is not a pause: the tenant's data is on its way out, and
			// reactivating it would put a tenant back in service while its termination is pending.
			throw new IllegalStateException("Tenant '" + tenantId + "' is " + lifecycle.get().state()
					+ ": offboarding is under way, so it cannot be " + attempted
					+ ". Resume or complete the termination instead.");
		}
	}

	private static <T> T platform(Supplier<T> action) {
		return TenantContext.callInPlatformScope(action);
	}

	private static void rejectSort(QuerySort sort) {
		if (sort != null) {
			throw new IllegalArgumentException("The tenant console does not sort: the registry is always read in "
					+ "display-name order and the list declares no sortable column, so a sort cannot be honoured: " + sort);
		}
	}

	private static Criteria criteria(String text, QueryFilter filter) {
		List<String> conditions = new ArrayList<>();
		Map<String, Object> parameters = new LinkedHashMap<>();
		if (filter != null) {
			if (!(filter instanceof TenantConsoleFilter consoleFilter)) {
				throw new IllegalArgumentException("Unsupported filter " + filter.getClass().getName()
						+ ": the tenant console accepts only " + TenantConsoleFilter.class.getName()
						+ " (status and plan chips)");
			}
			consoleFilter.status().ifPresent(status -> {
				conditions.add("t.status = :status");
				parameters.put("status", status);
			});
			consoleFilter.plan().ifPresent(plan -> {
				conditions.add("t.plan = :plan");
				parameters.put("plan", plan);
			});
		}
		if (text != null && !text.isBlank()) {
			// The wildcards of LIKE are escaped so a search for "50%" looks for that text instead of
			// matching everything: an operator's search must never widen the result set by accident.
			conditions.add("(lower(t.name) like :term escape '\\' or lower(t.tenantId) like :term escape '\\')");
			parameters.put("term", "%" + escapeLike(text.trim().toLowerCase(Locale.ROOT)) + "%");
		}
		return new Criteria(conditions, parameters);
	}

	private static String escapeLike(String value) {
		return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
	}

	private static String displayOf(TenantDetails tenant) {
		String name = tenant.getName();
		return name == null || name.isBlank() ? tenant.getTenantId() : name;
	}

	private static String requireText(String value, String message) {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException(message);
		}
		return value.trim();
	}

	private static String trimToNull(String value) {
		return value == null || value.isBlank() ? null : value.trim();
	}

	/** The conditions and parameters of one registry query, built from the closed filter set. */
	private record Criteria(List<String> conditions, Map<String, Object> parameters) {

		String where() {
			return conditions.isEmpty() ? "" : " where " + String.join(" and ", conditions);
		}

		/** Appends one more condition, starting the where clause when there is none yet. */
		String and(String condition) {
			return conditions.isEmpty() ? " where " + condition : " and " + condition;
		}

		<T> TypedQuery<T> apply(TypedQuery<T> query) {
			parameters.forEach(query::setParameter);
			return query;
		}
	}
}

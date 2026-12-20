package com.holonplatform.multitenant.admin.console;

import java.util.Objects;
import java.util.Optional;

import com.holonplatform.core.query.QueryFilter;
import com.holonplatform.multitenant.TenantPlan;
import com.holonplatform.multitenant.TenantStatus;

/**
 * The closed set of filters the tenant console understands: a status, a plan, or both.
 *
 * <p>The console service translates exactly this filter into the registry query and rejects every
 * other {@link QueryFilter} instead of widening or ignoring it, so a filter the screens did not
 * declare can never silently return more rows than the operator asked for. The filter chips of the
 * list and of the detail's master pane are the only producers.
 */
public final class TenantConsoleFilter implements QueryFilter {

	private static final long serialVersionUID = 1L;

	private final TenantStatus status;
	private final TenantPlan plan;

	private TenantConsoleFilter(TenantStatus status, TenantPlan plan) {
		this.status = status;
		this.plan = plan;
	}

	/** A filter on the tenant status. */
	public static TenantConsoleFilter status(TenantStatus status) {
		return new TenantConsoleFilter(Objects.requireNonNull(status, "status must not be null"), null);
	}

	/** A filter on the tenant plan. */
	public static TenantConsoleFilter plan(TenantPlan plan) {
		return new TenantConsoleFilter(null, Objects.requireNonNull(plan, "plan must not be null"));
	}

	/** A filter on both; at least one of the two must be given. */
	public static TenantConsoleFilter of(TenantStatus status, TenantPlan plan) {
		if (status == null && plan == null) {
			throw new IllegalArgumentException("A console filter constrains the status, the plan, or both");
		}
		return new TenantConsoleFilter(status, plan);
	}

	public Optional<TenantStatus> status() {
		return Optional.ofNullable(status);
	}

	public Optional<TenantPlan> plan() {
		return Optional.ofNullable(plan);
	}

	@Override
	public void validate() {
		// Nothing to validate: both constraints are enums and at least one of them is set.
	}

	@Override
	public String toString() {
		return "TenantConsoleFilter[status=" + status + ", plan=" + plan + "]";
	}
}

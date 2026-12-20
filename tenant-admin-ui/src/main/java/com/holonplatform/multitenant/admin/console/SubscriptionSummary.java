package com.holonplatform.multitenant.admin.console;

import java.time.Instant;

import com.holonplatform.multitenant.TenantPlan;

/**
 * What the console shows about a tenant's subscription. Deliberately free of billing types: the
 * billing module is an optional dependency, so the screens read this instead of the entity.
 *
 * @param tenantId    the tenant
 * @param plan        the subscribed plan
 * @param status      the subscription status name, e.g. {@code ACTIVE} or {@code PAST_DUE}
 * @param periodStart start of the current billing period, or null when unbounded
 * @param periodEnd   end of the current billing period, or null when unbounded
 * @param trialEnd    end of the trial, or null
 * @param cancelledAt when the subscription was cancelled, or null
 */
public record SubscriptionSummary(String tenantId, TenantPlan plan, String status, Instant periodStart,
		Instant periodEnd, Instant trialEnd, Instant cancelledAt) {
}

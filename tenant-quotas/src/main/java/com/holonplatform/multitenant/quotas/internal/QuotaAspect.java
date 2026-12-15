package com.holonplatform.multitenant.quotas.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.quotas.QuotaEnforcementPolicy;
import com.holonplatform.multitenant.quotas.QuotaReservation;
import com.holonplatform.multitenant.quotas.TenantQuotaService;
import com.holonplatform.multitenant.quotas.annotation.EnforceQuota;
import com.holonplatform.multitenant.quotas.exception.QuotaConfigurationException;
import com.holonplatform.multitenant.quotas.exception.QuotaExceededException;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;

/**
 * AOP aspect that enforces {@link EnforceQuota} around annotated methods.
 *
 * <h2>Reserve, then proceed</h2>
 * <p>The aspect does not simply check the quota and then continue: it takes a
 * {@link QuotaReservation} (an atomic claim on one unit) before running the method and commits
 * it only if the method returns normally. A concurrent caller in the same instance therefore
 * sees the in-flight unit and is refused at the limit, and a method that throws gives its unit
 * back instead of leaking it.
 *
 * <h2>No tenant bound</h2>
 * <p>An {@code @EnforceQuota} method invoked with no tenant in {@link TenantContext} — platform
 * or admin code — cannot be evaluated against a plan. That used to be a silent bypass; by
 * default the aspect now fails closed with a {@link QuotaConfigurationException}. Applications
 * that legitimately call quota-annotated methods from platform code can opt out with
 * {@code holon.tenant.quotas.fail-on-missing-tenant=false}, which restores the bypass.
 */
@Aspect
@Order(20)
public class QuotaAspect {

    private static final Logger log = LoggerFactory.getLogger(QuotaAspect.class);

    private final TenantQuotaService quotaService;
    private final QuotaEnforcementPolicy policy;

    /**
     * Creates an aspect using the strict {@link QuotaEnforcementPolicy#strict() policy}.
     *
     * @param quotaService the quota service; must not be null
     */
    public QuotaAspect(TenantQuotaService quotaService) {
        this(quotaService, QuotaEnforcementPolicy.strict());
    }

    /**
     * Creates an aspect with an explicit policy.
     *
     * @param quotaService the quota service; must not be null
     * @param policy       what to do when the quota cannot be evaluated; {@code null} means strict
     */
    public QuotaAspect(TenantQuotaService quotaService, QuotaEnforcementPolicy policy) {
        this.quotaService = quotaService;
        this.policy = policy != null ? policy : QuotaEnforcementPolicy.strict();
    }

    @Around("@annotation(enforceQuota)")
    public Object enforce(ProceedingJoinPoint joinPoint, EnforceQuota enforceQuota) throws Throwable {
        String tenantId = TenantContext.peekTenantId();
        if (tenantId == null) {
            if (policy.failOnMissingTenant()) {
                throw new QuotaConfigurationException(enforceQuota.value(),
                        "@EnforceQuota('" + enforceQuota.value() + "') cannot be evaluated: no "
                                + "tenant is bound to the current context. Bind one, or set "
                                + "holon.tenant.quotas.fail-on-missing-tenant=false to bypass "
                                + "quota enforcement outside a tenant context");
            }
            log.trace("@EnforceQuota('{}') bypassed — no tenant context", enforceQuota.value());
            return joinPoint.proceed();
        }

        QuotaReservation reservation;
        try {
            reservation = quotaService.reserve(tenantId, enforceQuota.value());
        } catch (QuotaExceededException e) {
            // Re-raise with the message configured on the annotation.
            log.debug("@EnforceQuota('{}') exceeded for tenant '{}': limit={}, usage={}",
                    enforceQuota.value(), tenantId, e.getLimit(), e.getCurrentUsage());
            throw new QuotaExceededException(e.getQuotaKey(), e.getLimit(), e.getCurrentUsage(),
                    enforceQuota.message());
        }

        boolean committed = false;
        try {
            Object returned = joinPoint.proceed();
            reservation.commit();
            committed = true;
            return returned;
        } finally {
            if (!committed) {
                // The method threw: the unit it reserved was never consumed.
                reservation.release();
            }
        }
    }
}

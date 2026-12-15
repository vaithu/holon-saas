package com.holonplatform.multitenant.audit.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.audit.ActorResolver;
import com.holonplatform.multitenant.audit.AuditEntry;
import com.holonplatform.multitenant.audit.AuditSeverity;
import com.holonplatform.multitenant.audit.IpAddressResolver;
import com.holonplatform.multitenant.audit.TenantAuditService;
import com.holonplatform.multitenant.audit.annotation.Audited;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.expression.Expression;
import org.springframework.expression.ExpressionParser;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Spring AOP aspect that intercepts methods annotated with {@link Audited} and
 * forwards the result to {@link TenantAuditService}.
 *
 * <h2>Tenant resolution</h2>
 * <p>The tenant is read from {@link TenantContext#peekTenantId()}. If no tenant
 * is set (background job, admin operation) the entry is logged under the synthetic
 * tenant {@code "system"}.
 *
 * <h2>Actor resolution</h2>
 * <p>Delegated to the injected {@link ActorResolver} (default: {@code "system"}).
 *
 * <h2>SpEL resource ID</h2>
 * <p>If {@link Audited#resourceIdExpression()} is non-blank it is evaluated as a
 * SpEL expression against the method parameters. Parsing is cached per method.
 *
 * <h2>Failure logging</h2>
 * <p>When {@link Audited#logOnFailure()} is {@code true} and the intercepted method
 * throws, an {@link AuditSeverity#WARNING} entry is logged before re-throwing, through
 * {@link TenantAuditService#logFailure(AuditEntry)} so that it survives the rollback of the
 * failed operation.
 *
 * <h2>Transaction alignment</h2>
 * <p>The success entry is written through {@link TenantAuditService#log(AuditEntry)}, which
 * joins the caller's transaction: the audit row is committed or rolled back <em>with</em> the
 * operation it describes. This is what stops a rolled-back business call from leaving a
 * "success" entry behind — the aspect deliberately performs no after-commit callback of its
 * own, because the persistence layer's transaction boundary is the authoritative one.
 *
 * <h2>Client IP</h2>
 * <p>When an {@link IpAddressResolver} is configured (the auto-configuration registers one
 * that reads the current servlet request when Spring Web is on the classpath) the resolved
 * address is stored in {@link AuditEntry#getIpAddress()}; outside a request thread it is
 * simply left {@code null}.
 *
 * <h2>Audit write failures</h2>
 * <p>An exception from the audit service is logged at {@code ERROR} with the full stack trace
 * rather than swallowed at {@code WARN}: the entry is lost, and that must be visible in
 * production logs. The exception is still not re-thrown after the business method has already
 * completed — except when {@link TenantAuditService#log(AuditEntry)} runs inside the same
 * transaction, where the failed write itself marks that transaction rollback-only and aborts
 * the business change (fail closed).
 */
@Aspect
public class AuditAspect {

    private static final Logger log = LoggerFactory.getLogger(AuditAspect.class);

    private static final String SYSTEM_TENANT = "system";

    private final TenantAuditService auditService;
    private final ActorResolver      actorResolver;
    private final IpAddressResolver  ipAddressResolver;
    private final ExpressionParser   spelParser    = new SpelExpressionParser();
    private final ConcurrentHashMap<String, Expression> exprCache = new ConcurrentHashMap<>();
    private final ParameterNameDiscoverer parameterNameDiscoverer = new DefaultParameterNameDiscoverer();

    /**
     * Creates an aspect that resolves the acting principal but no client IP address.
     *
     * @param auditService  the audit service to write to; must not be null
     * @param actorResolver the acting-principal resolver; must not be null
     */
    public AuditAspect(TenantAuditService auditService, ActorResolver actorResolver) {
        this(auditService, actorResolver, IpAddressResolver.NONE);
    }

    /**
     * Creates an aspect that also records the originating client IP address.
     *
     * @param auditService      the audit service to write to; must not be null
     * @param actorResolver     the acting-principal resolver; must not be null
     * @param ipAddressResolver the client-IP resolver; {@code null} disables IP capture
     */
    public AuditAspect(TenantAuditService auditService, ActorResolver actorResolver,
                       IpAddressResolver ipAddressResolver) {
        this.auditService  = Objects.requireNonNull(auditService, "auditService must not be null");
        this.actorResolver = Objects.requireNonNull(actorResolver, "actorResolver must not be null");
        this.ipAddressResolver = ipAddressResolver != null ? ipAddressResolver : IpAddressResolver.NONE;
    }

    @Around("@annotation(audited)")
    public Object around(ProceedingJoinPoint pjp, Audited audited) throws Throwable {
        try {
            Object result = pjp.proceed();
            recordEntry(pjp, audited);
            return result;
        } catch (Throwable t) {
            if (audited.logOnFailure()) {
                recordFailureEntry(pjp, audited, t);
            }
            throw t;
        }
    }

    // ── Private helpers ───────────────────────────────────────────────────────

    private void recordEntry(ProceedingJoinPoint pjp, Audited audited) {
        try {
            String tenantId = resolveTenantId();
            String actor    = actorResolver.resolveActor();
            String desc     = audited.description().isBlank()
                    ? audited.action().getDescription()
                    : audited.description();

            AuditEntry.Builder builder = AuditEntry.builder(tenantId, audited.action())
                    .actor(actor)
                    .severity(audited.severity())
                    .description(desc);

            if (!audited.resourceType().isBlank()) {
                builder.resourceType(audited.resourceType());
            }
            if (!audited.resourceIdExpression().isBlank()) {
                String id = evalResourceId(pjp, audited.resourceIdExpression());
                builder.resourceId(id);
            }
            String ipAddress = resolveIpAddress();
            if (ipAddress != null) {
                builder.ipAddress(ipAddress);
            }

            auditService.log(builder.build());
        } catch (Exception e) {
            log.error("Failed to record audit entry for @Audited method '{}'",
                    pjp.getSignature().toShortString(), e);
        }
    }

    private void recordFailureEntry(ProceedingJoinPoint pjp, Audited audited, Throwable failure) {
        try {
            String tenantId = resolveTenantId();
            String actor    = actorResolver.resolveActor();
            String desc     = (audited.description().isBlank()
                    ? audited.action().getDescription()
                    : audited.description())
                    + " [FAILED: " + failure.getMessage() + "]";

            AuditEntry.Builder builder = AuditEntry.builder(tenantId, audited.action())
                    .actor(actor)
                    .severity(AuditSeverity.WARNING)
                    .description(desc);

            if (!audited.resourceType().isBlank()) {
                builder.resourceType(audited.resourceType());
            }
            String ipAddress = resolveIpAddress();
            if (ipAddress != null) {
                builder.ipAddress(ipAddress);
            }

            auditService.logFailure(builder.build());
        } catch (Exception e) {
            log.error("Failed to record failure audit entry for @Audited method '{}'",
                    pjp.getSignature().toShortString(), e);
        }
    }

    private String resolveIpAddress() {
        try {
            String ip = ipAddressResolver.resolveIpAddress();
            return (ip != null && !ip.isBlank()) ? ip : null;
        } catch (RuntimeException e) {
            log.debug("Could not resolve client IP address: {}", e.getMessage());
            return null;
        }
    }

    private static String resolveTenantId() {
        String tid = TenantContext.peekTenantId();
        return tid != null ? tid : SYSTEM_TENANT;
    }

    private String evalResourceId(ProceedingJoinPoint pjp, String spelExpr) {
        try {
            Expression  expr   = exprCache.computeIfAbsent(spelExpr, spelParser::parseExpression);
            MethodSignature sig = (MethodSignature) pjp.getSignature();
            Object[]     args   = pjp.getArgs();

            StandardEvaluationContext ctx = new StandardEvaluationContext(pjp.getThis());

            // Expose args by position: #a0, #a1, ... and #p0, #p1, ...
            for (int i = 0; i < args.length; i++) {
                ctx.setVariable("a" + i, args[i]);
                ctx.setVariable("p" + i, args[i]);
            }

            // Expose args by name. Spring's discoverer reads the names javac records under
            // -parameters; AspectJ's own signature does not expose them for proxy-based advice.
            String[] paramNames = parameterNameDiscoverer.getParameterNames(sig.getMethod());
            if (paramNames != null) {
                for (int i = 0; i < paramNames.length && i < args.length; i++) {
                    ctx.setVariable(paramNames[i], args[i]);
                }
            }

            Object val = expr.getValue(ctx);
            return val != null ? val.toString() : null;
        } catch (Exception e) {
            log.debug("Could not evaluate resourceIdExpression '{}': {}", spelExpr, e.getMessage());
            return null;
        }
    }
}


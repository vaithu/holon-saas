package com.holonplatform.multitenant.onboarding.internal;

import com.holonplatform.multitenant.TenantContext;
import com.holonplatform.multitenant.TenantDetails;
import com.holonplatform.multitenant.TenantIdentifiers;
import com.holonplatform.multitenant.TenantStatus;
import com.holonplatform.multitenant.data.migration.TenantSchemaInitializer;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleAttributes;
import com.holonplatform.multitenant.lifecycle.TenantLifecycleEvent;
import com.holonplatform.multitenant.onboarding.ProvisioningHistoryEntry;
import com.holonplatform.multitenant.onboarding.TenantOnboardingRequest;
import com.holonplatform.multitenant.onboarding.TenantOnboardingResult;
import com.holonplatform.multitenant.onboarding.TenantOnboardingService;
import com.holonplatform.multitenant.onboarding.TenantRepository;
import com.holonplatform.multitenant.onboarding.event.TenantOnboardingCompletedEvent;
import com.holonplatform.multitenant.onboarding.event.TenantOnboardingFailedEvent;
import com.holonplatform.multitenant.onboarding.exception.TenantAlreadyExistsException;
import com.holonplatform.multitenant.onboarding.exception.TenantOnboardingException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Default {@link TenantOnboardingService} implementation.
 *
 * <h3>Thread safety</h3>
 * <p>This class is stateless. Initial tenant creation is atomic via
 * {@link TenantRepository#create(TenantDetails)}: a concurrent loser receives
 * {@link TenantAlreadyExistsException} and does <strong>not</strong> roll back the winner's
 * row. Rollback only removes the record (and schema) this invocation created.
 */
public class DefaultTenantOnboardingService implements TenantOnboardingService {

    private static final Logger log = LoggerFactory.getLogger(DefaultTenantOnboardingService.class);

    private final TenantRepository         repository;
    private final TenantSchemaInitializer  schemaInitializer;  // null → SHARED strategy (no schema creation)
    private final ApplicationEventPublisher eventPublisher;

    /**
     * Full constructor (schema-per-tenant mode).
     *
     * @param repository       tenant persistence SPI; must not be null
     * @param schemaInitializer Flyway orchestrator; may be null for SHARED strategy
     * @param eventPublisher   Spring event publisher; must not be null
     */
    public DefaultTenantOnboardingService(TenantRepository repository,
                                          TenantSchemaInitializer schemaInitializer,
                                          ApplicationEventPublisher eventPublisher) {
        this.repository       = Objects.requireNonNull(repository,       "repository must not be null");
        this.schemaInitializer = schemaInitializer;    // intentionally nullable
        this.eventPublisher   = Objects.requireNonNull(eventPublisher,   "eventPublisher must not be null");
    }

    // -------------------------------------------------------------------------
    // TenantOnboardingService
    // -------------------------------------------------------------------------

    @Override
    public TenantOnboardingResult onboard(TenantOnboardingRequest request) {
        Objects.requireNonNull(request, "request must not be null");
        return withoutTenantScope(() -> doOnboard(request));
    }

    private TenantOnboardingResult doOnboard(TenantOnboardingRequest request) {

        String tenantId = request.tenantId();
        log.info("Starting onboarding for tenant '{}' (plan={})", tenantId, request.plan());

        // ── 0. Identifier validation ───────────────────────────────────────
        // onboard() is a public SPI: unlike SignupService (which validates its own input),
        // a platform operator / admin console can call this with an arbitrary identifier.
        // The identifier ends up concatenated into a database schema name and interpolated
        // into DDL, so it must be validated here rather than trusted from the caller.
        if (!TenantIdentifiers.isValid(tenantId)) {
            log.warn("Onboarding rejected — invalid tenant identifier '{}'", tenantId);
            throw new TenantOnboardingException(String.valueOf(tenantId),
                    new IllegalArgumentException("Invalid tenant identifier '" + tenantId + "' — must be "
                            + TenantIdentifiers.RULE_DESCRIPTION));
        }

        // ── 1. Fast duplicate check (not the atomicity guarantee) ──────────
        if (platformCall(() -> repository.exists(tenantId))) {
            log.warn("Onboarding rejected — tenant '{}' already exists", tenantId);
            throw new TenantAlreadyExistsException(tenantId);
        }

        // ── 2. Atomically persist tenant in PROVISIONING state ─────────────
        TenantDetails provisioning = buildDetails(request, TenantStatus.PROVISIONING);
        try {
            platformCall(() -> {
                repository.create(provisioning);
                return null;
            });
            log.debug("Tenant '{}' persisted with status PROVISIONING", tenantId);
        } catch (TenantAlreadyExistsException alreadyExists) {
            // Lost a creation race: the row belongs to the winner — never roll it back.
            log.warn("Onboarding rejected — tenant '{}' was created concurrently", tenantId);
            throw alreadyExists;
        } catch (RuntimeException createFailure) {
            // Nothing was created by this invocation, so there is nothing to roll back.
            log.error("Failed to persist PROVISIONING tenant '{}'", tenantId, createFailure);
            throw new TenantOnboardingException(tenantId, createFailure);
        }

        // ── 3-5. Schema migration, activation, events (with rollback) ──────
        return provisionAndActivate(provisioning, true, false);
    }

    @Override
    public TenantOnboardingResult resumeProvisioning(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return withoutTenantScope(() -> doResumeProvisioning(tenantId));
    }

    private TenantOnboardingResult doResumeProvisioning(String tenantId) {
        if (!TenantIdentifiers.isValid(tenantId)) {
            throw new TenantOnboardingException(String.valueOf(tenantId),
                    new IllegalArgumentException("Invalid tenant identifier '" + tenantId + "' — must be "
                            + TenantIdentifiers.RULE_DESCRIPTION));
        }
        Optional<TenantDetails> found = platformCall(() -> repository.findById(tenantId));
        TenantDetails existing = found
                .orElseThrow(() -> new TenantOnboardingException(tenantId,
                        "Tenant '" + tenantId + "' does not exist and cannot be resumed"));
        if (existing.status() == TenantStatus.ACTIVE) {
            return TenantOnboardingResult.success(existing);
        }
        if (existing.status() != TenantStatus.PROVISIONING) {
            throw new TenantOnboardingException(tenantId,
                    "Tenant '" + tenantId + "' is in status " + existing.status()
                            + " and cannot be resumed (only PROVISIONING or ACTIVE)");
        }
        log.info("Resuming provisioning for tenant '{}'", tenantId);
        TenantDetails withHistory = ProvisioningHistoryCodec.append(existing,
                ProvisioningHistoryEntry.of(ProvisioningHistoryEntry.RESUME_STARTED, "resume requested"));
        platformCall(() -> {
            repository.save(withHistory);
            return null;
        });
        return provisionAndActivate(withHistory, false, true);
    }

    @Override
    public int cleanupStaleProvisioning(Duration maxAge) {
        return cleanupStaleProvisioning(maxAge, () -> true);
    }

    @Override
    public int cleanupStaleProvisioning(Duration maxAge, java.util.function.BooleanSupplier lockHeld) {
        Objects.requireNonNull(maxAge, "maxAge must not be null");
        if (maxAge.isNegative()) {
            throw new IllegalArgumentException("maxAge must not be negative");
        }
        java.util.function.BooleanSupplier lease = lockHeld != null ? lockHeld : () -> true;
        return withoutTenantScope(() -> doCleanupStaleProvisioning(maxAge, lease));
    }

    private int doCleanupStaleProvisioning(Duration maxAge, java.util.function.BooleanSupplier lockHeld) {
        long cutoff = System.currentTimeMillis() - maxAge.toMillis();
        List<TenantDetails> all = platformCall(() -> repository.findAll());
        int removed = 0;
        for (TenantDetails tenant : all) {
            if (!lockHeld.getAsBoolean()) {
                log.warn("Job lock lease lost — stopping stale provisioning cleanup with tenants remaining");
                break;
            }
            if (tenant.status() != TenantStatus.PROVISIONING) {
                continue;
            }
            Long startedAt = parseTimestamp(
                    tenant.attributes().get(PROVISIONING_STARTED_AT_ATTRIBUTE));
            if (startedAt == null) {
                log.warn("PROVISIONING tenant '{}' has no provisioning timestamp — treating it as "
                        + "stale (legacy/manual row)", tenant.tenantId());
            } else if (startedAt > cutoff) {
                continue;
            }
            try {
                TenantDetails cleaned = ProvisioningHistoryCodec.append(tenant,
                        ProvisioningHistoryEntry.of(ProvisioningHistoryEntry.STALE_CLEANED,
                                "stale PROVISIONING row cleaned up"));
                dropSchemaBestEffort(tenant.tenantId());
                try {
                    platformCall(() -> {
                        repository.deleteById(tenant.tenantId());
                        return null;
                    });
                } catch (Exception deleteEx) {
                    log.warn("Repository could not delete stale PROVISIONING tenant '{}' ({}) — "
                            + "marking it DELETED", tenant.tenantId(), deleteEx.getMessage());
                    platformCall(() -> {
                        repository.save(cleaned.toBuilder().status(TenantStatus.DELETED).build());
                        return null;
                    });
                }
                removed++;
                publishLifecycleEvent(tenant.tenantId(), TenantLifecycleEvent.Phase.PROVISIONING_STALE_RECOVERED,
                        TenantStatus.PROVISIONING, TenantStatus.DELETED,
                        Map.of("provisioningStartedAt", startedAt == null ? "unknown" : Long.toString(startedAt)));
                log.warn("Cleaned up stale PROVISIONING tenant '{}' (provisioning started at {})",
                        tenant.tenantId(), startedAt);
            } catch (Exception e) {
                log.error("Failed to clean up stale PROVISIONING tenant '{}'", tenant.tenantId(), e);
            }
        }
        return removed;
    }

    /**
     * Runs migration, activation and event publication for a persisted PROVISIONING tenant.
     * When {@code deleteRowOnFailure} is true the row was created by this invocation and may be
     * rolled back on failure; when false (resume), the existing row is left for a later retry.
     */
    private TenantOnboardingResult provisionAndActivate(TenantDetails provisioning,
                                                        boolean deleteRowOnFailure,
                                                        boolean resumed) {
        String tenantId = provisioning.tenantId();
        try {
            if (schemaInitializer != null) {
                log.info("Running schema migration for tenant '{}'", tenantId);
                platformCall(() -> {
                    schemaInitializer.migrate(tenantId);
                    return null;
                });
            } else {
                log.debug("No TenantSchemaInitializer present — skipping schema provision for '{}'", tenantId);
            }

            // ── Activate ───────────────────────────────────────────────────
            TenantDetails activeDetails = provisioning.toBuilder()
                    .status(TenantStatus.ACTIVE)
                    .build();
            TenantDetails active = ProvisioningHistoryCodec.append(activeDetails,
                    ProvisioningHistoryEntry.of(ProvisioningHistoryEntry.PROVISIONING_ACTIVATED,
                            resumed ? "provisioning resumed" : "onboarded"));
            platformCall(() -> {
                repository.save(active);
                return null;
            });
            log.info("Tenant '{}' onboarded and activated successfully", tenantId);

            // ── Publish success event; surface listener failures ───────────
            List<Throwable> listenerFailures = new ArrayList<>();
            Throwable completedEventFailure = publishSafely(new TenantOnboardingCompletedEvent(this, active));
            if (completedEventFailure != null) {
                listenerFailures.add(completedEventFailure);
            }

            return TenantOnboardingResult.success(active, listenerFailures);

        } catch (Exception ex) {

            TenantDetails failed = ProvisioningHistoryCodec.append(provisioning,
                    ProvisioningHistoryEntry.of(
                            resumed ? ProvisioningHistoryEntry.RESUME_FAILED
                                    : ProvisioningHistoryEntry.PROVISIONING_FAILED,
                            ex.getMessage()));

            if (deleteRowOnFailure) {
                rollback(tenantId, failed);
            } else {
                persistFailureHistoryBestEffort(tenantId, failed);
            }

            Throwable failedEventFailure = publishSafely(new TenantOnboardingFailedEvent(this, tenantId, ex));
            TenantOnboardingException onboardingException = new TenantOnboardingException(tenantId, ex);
            if (failedEventFailure != null) {
                onboardingException.addSuppressed(failedEventFailure);
            }
            throw onboardingException;
        }
    }

    /**
     * Undoes everything <em>this invocation</em> created: drops the schema (best effort) and
     * removes the {@code PROVISIONING} record written before schema provisioning was attempted.
     *
     * <p>Falls back to marking the record {@code DELETED} if the repository cannot remove it —
     * a {@link TenantRepository} implementation predating {@code deleteById} refuses by default
     * rather than risk destroying data it does not understand. The fallback restores the old
     * behaviour, tombstone and all, which is worse but never worse than failing outright.
     *
     * <p>Never called for a creation-race loser: only the invocation that actually created the
     * row and schema may remove them.
     */
    private void rollback(String tenantId, TenantDetails provisioning) {
        if (schemaInitializer != null) {
            try {
                platformCall(() -> {
                    schemaInitializer.dropSchema(tenantId);
                    return null;
                });
                log.warn("Removed schema for tenant '{}' after onboarding failure", tenantId);
            } catch (Exception schemaEx) {
                log.error("Could not drop schema for tenant '{}' after onboarding failure", tenantId, schemaEx);
            }
        }
        try {
            platformCall(() -> {
                repository.deleteById(tenantId);
                return null;
            });
            log.warn("Tenant '{}' record removed after onboarding failure — the identifier is free again",
                    tenantId);
            return;
        } catch (Exception deleteEx) {
            log.warn("Repository could not remove tenant '{}' after onboarding failure ({}) — "
                    + "falling back to marking it DELETED, which leaves the identifier unavailable",
                    tenantId, deleteEx.getMessage());
        }
        try {
            platformCall(() -> {
                repository.save(provisioning.toBuilder().status(TenantStatus.DELETED).build());
                return null;
            });
            log.warn("Tenant '{}' marked DELETED after onboarding failure", tenantId);
        } catch (Exception rollbackEx) {
            log.error("Could not roll back tenant '{}' to DELETED state", tenantId, rollbackEx);
        }
    }

    @Override
    public List<ProvisioningHistoryEntry> provisioningHistory(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return withoutTenantScope(() -> platformCall(() -> repository.findById(tenantId)
                .map(tenant -> ProvisioningHistoryCodec.decode(
                        tenant.attributes().get(TenantLifecycleAttributes.PROVISIONING_HISTORY)))
                .orElse(List.of())));
    }

    /**
     * Records a failed resume attempt on the existing PROVISIONING row so operators can see how
     * often recovery was tried. Best effort: a failure here must not mask the original error.
     */
    private void persistFailureHistoryBestEffort(String tenantId, TenantDetails failed) {
        try {
            platformCall(() -> {
                repository.save(failed);
                return null;
            });
        } catch (RuntimeException e) {
            log.warn("Could not record failed provisioning attempt for tenant '{}'", tenantId, e);
        }
    }

    private void publishLifecycleEvent(String tenantId, TenantLifecycleEvent.Phase phase,
            TenantStatus previousStatus, TenantStatus newStatus, Map<String, String> details) {
        publishSafely(new TenantLifecycleEvent(this, tenantId, phase, previousStatus, newStatus, details));
    }

    private void dropSchemaBestEffort(String tenantId) {
        if (schemaInitializer == null) {
            return;
        }
        try {
            platformCall(() -> {
                schemaInitializer.dropSchema(tenantId);
                return null;
            });
        } catch (Exception e) {
            log.error("Could not drop schema for stale tenant '{}'", tenantId, e);
        }
    }

    @Override
    public boolean isOnboarded(String tenantId) {
        Objects.requireNonNull(tenantId, "tenantId must not be null");
        return withoutTenantScope(() -> platformCall(() -> repository.exists(tenantId)));
    }

    /**
     * Runs an onboarding operation with no tenant in scope, restoring whatever was in scope
     * afterwards.
     *
     * <p>The tenant registry is platform-level data: one table listing every tenant, living in
     * the platform schema. Onboarding can perfectly well be called from inside a tenant-scoped
     * request — an admin console signed in to one workspace creating another is the obvious
     * case. Clearing the caller's tenant here ensures registry operations (and event listeners
     * that are not tenant-scoped) never accidentally address the caller's tenant schema.
     */
    private <T> T withoutTenantScope(Supplier<T> operation) {
        Optional<TenantDetails> previous = TenantContext.get();
        if (previous.isPresent()) {
            TenantContext.clear();
        }
        try {
            return operation.get();
        } finally {
            previous.ifPresent(TenantContext::set);
        }
    }

    /**
     * Runs a platform-schema database operation with the explicit platform-scope marker set,
     * so the fail-closed tenant DataSource routes to the bootstrap/platform pool. Kept narrow
     * (per database call, not across event publication) so a tenant-scoped event listener
     * cannot inherit the platform marker and be routed to the wrong schema.
     */
    private <T> T platformCall(Supplier<T> operation) {
        return TenantContext.callInPlatformScope(operation);
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static TenantDetails buildDetails(TenantOnboardingRequest req, TenantStatus status) {
        TenantDetails.Builder b = TenantDetails.builder(req.tenantId())
                .name(req.name() != null ? req.name() : req.tenantId())
                .plan(req.plan())
                .status(status)
                .locale(req.locale())
                .timezone(req.timezone())
                .attributes(req.attributes());
        if (req.adminEmail() != null) {
            b.attribute("adminEmail", req.adminEmail());
        }
        if (status == TenantStatus.PROVISIONING) {
            b.attribute(PROVISIONING_STARTED_AT_ATTRIBUTE, Long.toString(System.currentTimeMillis()));
        }
        TenantDetails details = b.build();
        if (status == TenantStatus.PROVISIONING) {
            details = ProvisioningHistoryCodec.append(details,
                    ProvisioningHistoryEntry.of(ProvisioningHistoryEntry.PROVISIONING_STARTED,
                            "onboard requested"));
        }
        return details;
    }

    private static Long parseTimestamp(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Publishes an event, returning any failure instead of swallowing it. Listener failures are
     * logged at ERROR (never DEBUG) and surfaced in the result (or as a suppressed exception on
     * the onboarding failure), so callers can see that post-activation work did not complete.
     */
    private Throwable publishSafely(ApplicationEvent event) {
        try {
            eventPublisher.publishEvent(event);
            return null;
        } catch (Exception e) {
            log.error("Failed to publish {} — listener failure surfaced in the onboarding result/exception",
                    event.getClass().getSimpleName(), e);
            return e;
        }
    }
}
